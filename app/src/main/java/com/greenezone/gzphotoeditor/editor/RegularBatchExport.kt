package com.greenezone.gzphotoeditor.editor

import java.net.URI
import java.net.URISyntaxException
import java.text.Normalizer
import java.util.Collections
import java.util.Locale
import java.util.UUID

internal val ImageExportFormat.supportsOrdinaryBatchCatalogMetadata: Boolean
    get() = this == ImageExportFormat.PNG || this == ImageExportFormat.TIFF

internal val ImageExportFormat.isOrdinaryRegularBatchOutput: Boolean
    get() = this == ImageExportFormat.PNG || this == ImageExportFormat.JPEG ||
        this == ImageExportFormat.WEBP || this == ImageExportFormat.WEBP_LOSSLESS ||
        this == ImageExportFormat.BMP || this == ImageExportFormat.TIFF || this == ImageExportFormat.PDF

internal data class RegularBatchCatalogMetadataOptions(
    val includeCredit: Boolean = false,
    val includeCopyright: Boolean = false,
    val includeTitleCaption: Boolean = false
) {
    val hasSelection: Boolean get() = includeCredit || includeCopyright || includeTitleCaption
}

internal data class RegularBatchCatalogMetadata(
    val rights: RegularJpegRights?,
    val titleCaption: RegularCatalogXmp.TitleCaption?
) {
    init {
        require(rights?.usageTerms == null)
        require(rights?.creditLine != null || rights?.copyrightNotice != null || titleCaption != null)
    }
}

/** Immutable batch plan and receipts. The storage owner CAS-publishes each accepted revision. */
internal class RegularBatchExport private constructor(val snapshot: Snapshot) {
    val jobId: UUID get() = snapshot.jobId
    val revision: Long get() = snapshot.revision
    val status: JobStatus get() = snapshot.status
    val items: List<FrozenItem> get() = snapshot.items
    private val outputs = items.flatMap { it.outputs }.associateBy { it.plan.id }

    enum class JobStatus { ACTIVE, CANCEL_REQUESTED, CANCELED }
    enum class Phase { PLANNED, STAGED, COPYING, VERIFIED, UNCERTAIN, FAILED, CANCELED, SKIPPED }
    enum class Failure { SOURCE_UNAVAILABLE, SOURCE_CHANGED, LOW_STORAGE, ENCODE_FAILED }
    enum class Rejection { STALE, MISSING, WRONG_PHASE, ID_COLLISION, UNSAFE_DESTINATION, EVIDENCE_MISMATCH, LIMIT }
    enum class Rendering { REGULAR_SRGB_STRIP_INPUT_METADATA_V1 }

    data class Selection(val itemId: UUID, val itemVersion: Long, val revisionId: UUID, val outputs: List<Request>)

    data class Request(
        val id: UUID, val stem: String, val scopeUri: String, val settings: ExportSettings,
        val embedCatalogCredit: Boolean = false, val displayP3Png: Boolean = false,
        val nativePng16: Boolean = false, val nativeTiff16Profile: PrecisionTiff16.ColorSpace? = null,
        val embedCatalogCopyright: Boolean = false,
        val embedCatalogTitleCaption: Boolean = false,
        val ordinaryCatalogOptions: RegularBatchCatalogMetadataOptions? = null
    )

    data class OutputPlan internal constructor(
        val id: UUID, val stem: String, val scopeUri: String, val settings: ExportSettings,
        val numbered: Boolean = false, val jpegCreditLine: String? = null,
        val displayP3Png: Boolean = false, val nativePng16: Boolean = false,
        val nativeTiff16Profile: PrecisionTiff16.ColorSpace? = null,
        val jpegCopyrightNotice: String? = null,
        val nativeRights: RegularJpegRights? = null,
        val jpegTitleCaption: RegularCatalogXmp.TitleCaption? = null,
        val nativeTitleCaption: RegularCatalogXmp.TitleCaption? = null,
        val ordinaryCatalogMetadata: RegularBatchCatalogMetadata? = null,
        val basenameOverride: String? = null
    ) {
        val nativePrecision: Boolean get() = nativePng16 || nativeTiff16Profile != null
        val titleCaption: RegularCatalogXmp.TitleCaption? get() = nativeTitleCaption ?: jpegTitleCaption
        internal val requiresSizeReceipt: Boolean get() = nativePrecision || settings.customSize != null ||
            settings.format == ImageExportFormat.BMP || settings.format == ImageExportFormat.TIFF ||
            settings.format == ImageExportFormat.PDF
        val fileName: String get() {
            val name = basenameOverride ?: if (numbered) stem else stem + "-" + id.toString().replace("-", "")
            return name + "." + settings.format.extension
        }
        val mime: String get() = settings.format.mime

        fun matchesFileName(existing: String): Boolean {
            val compared = if (numbered || basenameOverride != null) {
                Normalizer.normalize(existing, Normalizer.Form.NFC)
            } else existing
            return compared.equals(fileName, ignoreCase = true)
        }
    }

    data class Bytes(val sha256: String, val length: Long) {
        init {
            require(isDigest(sha256) && length in 1L..MAX_STAGE_BYTES) { "Invalid staged or published bytes." }
        }
    }

    data class StagePixelSize(val width: Int, val height: Int) {
        init {
            require(width in 1..ImagePipeline.EXPORT_MAX_EDGE && height in 1..ImagePipeline.EXPORT_MAX_EDGE &&
                width.toLong() * height <= ExportPixelSize.MAX_PIXELS) { "Invalid batch output dimensions." }
        }

        internal fun matches(plan: OutputPlan): Boolean {
            val settings = plan.settings
            if (!settings.format.isOrdinaryRegularBatchOutput && plan.nativeTiff16Profile == null) return false
            val explicit = settings.customSize
            if (explicit != null) return width == explicit.width && height == explicit.height
            return settings.preset == SocialPreset.ORIGINAL ||
                (width == settings.preset.width && height == settings.preset.height)
        }
    }

    data class Stage(val id: UUID, val bytes: Bytes, val pixelSize: StagePixelSize? = null) {
        init { require(validId(id)) }
    }

    /**
     * The adapter supplies a verified, stable provider object key and excludes original aliases
     * or pre-existing unrelated documents before it passes an approved destination to the job.
     */
    data class Destination(val scopeUri: String, val uri: String, val objectKey: String) {
        init {
            require(canonicalUri(scopeUri) == scopeUri && canonicalUri(uri) == uri && uri != scopeUri &&
                URI(scopeUri).rawAuthority == URI(uri).rawAuthority && validText(objectKey, MAX_KEY_BYTES) && objectKey.isNotBlank() && objectKey == objectKey.trim()) {
                "Invalid batch destination."
            }
        }
    }

    data class Attempt(val id: UUID, val destination: Destination) {
        init { require(validId(id)) }
    }

    data class Publication(val attemptId: UUID, val destination: Destination, val independentlyRead: Bytes)

    data class Output internal constructor(
        val plan: OutputPlan,
        val phase: Phase = Phase.PLANNED,
        val stage: Stage? = null,
        val attempts: List<Attempt> = emptyList(),
        val publication: Publication? = null,
        val failure: Failure? = null,
        val skippedDestinationSetup: UUID? = null
    ) {
        /** Earlier attempts remain unresolved after an explicitly requested fresh destination. */
        val currentAttempt: Attempt? get() = attempts.lastOrNull()

        internal val canRedirectStage: Boolean get() = phase == Phase.STAGED && stage != null && attempts.isEmpty()

        internal val canSkipUnconfirmedDestination: Boolean
            get() = stage != null && when (phase) {
                Phase.STAGED, Phase.CANCELED -> attempts.isEmpty()
                Phase.UNCERTAIN -> attempts.isNotEmpty()
                else -> false
            }

        internal val canSkipFailedPreparation: Boolean
            get() = phase == Phase.FAILED && failure != null && failure != Failure.LOW_STORAGE &&
                stage == null && attempts.isEmpty() && publication == null
    }

    data class FrozenItem internal constructor(
        val id: UUID,
        val version: Long,
        val revisionId: UUID,
        val origin: RegularCatalog.ItemOrigin,
        val source: RegularCatalog.SourceAsset,
        val recipe: String,
        val outputs: List<Output>
    ) {
        fun document(): EditDocument = checkNotNull(EditDocumentCodec.decode(recipe))
    }

    data class Snapshot internal constructor(
        val jobId: UUID,
        val revision: Long,
        val status: JobStatus,
        val rendering: Rendering,
        val items: List<FrozenItem>,
        val numberedNames: RegularBatchNumberedNames? = null
    )

    sealed interface Update {
        data class Accepted(val job: RegularBatchExport) : Update
        data class Rejected(val reason: Rejection) : Update
    }

    val awaitingStorage: Boolean get() = status == JobStatus.ACTIVE && outputs.values.any(::storageFailure)

    fun output(id: UUID): Output? = outputs[id]

    fun stage(expected: Long, outputId: UUID, stage: Stage): Update =
        editOutput(expected, outputId) { output ->
            need(status == JobStatus.ACTIVE && output.phase == Phase.PLANNED, Rejection.WRONG_PHASE)
            need(newId(stage.id), Rejection.ID_COLLISION)
            need(stage.pixelSize?.matches(output.plan) != false, Rejection.EVIDENCE_MISMATCH)
            need(!output.plan.requiresSizeReceipt || stage.pixelSize != null, Rejection.EVIDENCE_MISMATCH)
            output.copy(phase = Phase.STAGED, stage = stage)
        }

    /** Regenerate only the exact unpublished stage. The adapter also checks its provider create marker. */
    fun regenerateStage(expected: Long, outputId: UUID, previous: Stage): Update =
        editOutput(expected, outputId) { output ->
            need(status == JobStatus.ACTIVE && output.phase == Phase.STAGED && output.attempts.isEmpty(),
                Rejection.WRONG_PHASE)
            need(output.plan.basenameOverride == null && output.stage == previous, Rejection.EVIDENCE_MISMATCH)
            output.copy(phase = Phase.PLANNED, stage = null)
        }

    fun failPreparation(expected: Long, outputId: UUID, failure: Failure): Update =
        editOutput(expected, outputId) { output ->
            need(status == JobStatus.ACTIVE && output.phase == Phase.PLANNED, Rejection.WRONG_PHASE)
            output.copy(phase = Phase.FAILED, failure = failure)
        }

    fun retryPreparation(expected: Long, outputId: UUID): Update =
        editOutput(expected, outputId) { output ->
            need(status == JobStatus.ACTIVE && output.phase == Phase.FAILED, Rejection.WRONG_PHASE)
            output.copy(phase = Phase.PLANNED, failure = null)
        }

    internal fun skipFailedPreparation(expected: Long, outputId: UUID): Update =
        editOutput(expected, outputId) { output ->
            need(status == JobStatus.ACTIVE && output.canSkipFailedPreparation, Rejection.WRONG_PHASE)
            output.copy(phase = Phase.SKIPPED)
        }

    /** Records the user disposition while retaining the unacknowledged create, stage, and prior attempts. */
    internal fun skipUnconfirmedDestination(expected: Long, outputId: UUID, reservationId: UUID): Update =
        editOutput(expected, outputId) { output ->
            need((status == JobStatus.ACTIVE || status == JobStatus.CANCELED) &&
                output.canSkipUnconfirmedDestination, Rejection.WRONG_PHASE)
            need(validId(reservationId) && newId(reservationId), Rejection.EVIDENCE_MISMATCH)
            output.copy(phase = Phase.SKIPPED, skippedDestinationSetup = reservationId)
        }

    /** Restarts only preparation rows that stopped before any provider attempt. */
    fun retryStorage(expected: Long): Update = change(expected) {
        need(awaitingStorage, Rejection.WRONG_PHASE)
        replaced(mapOutputs { if (storageFailure(it)) it.copy(phase = Phase.PLANNED, failure = null) else it })
    }

    internal fun redirectStaged(expected: Long, outputId: UUID, scopeUri: String): Update =
        editOutput(expected, outputId) { output ->
            need(status == JobStatus.ACTIVE && output.canRedirectStage, Rejection.WRONG_PHASE)
            need(canonicalUri(scopeUri) == scopeUri && scopeUri != output.plan.scopeUri, Rejection.UNSAFE_DESTINATION)
            need(items.none { it.source.uri == scopeUri } && outputs.values.none { other ->
                other.attempts.any { it.destination.uri == scopeUri } ||
                    (other.plan.id != outputId && other.plan.scopeUri == scopeUri &&
                        other.plan.matchesFileName(output.plan.fileName))
            }, Rejection.UNSAFE_DESTINATION)
            output.copy(plan = output.plan.copy(scopeUri = scopeUri))
        }

    internal fun renameStaged(expected: Long, outputId: UUID, basename: String): Update =
        editOutput(expected, outputId) { output ->
            need(status == JobStatus.ACTIVE && output.canRedirectStage, Rejection.WRONG_PHASE)
            need(RegularBatchNumberedNames.readCanonical(basename) != null, Rejection.UNSAFE_DESTINATION)
            val renamed = output.plan.copy(basenameOverride = basename)
            need(!renamed.matchesFileName(output.plan.fileName) && outputs.values.none { other ->
                other.plan.id != outputId && other.plan.scopeUri == renamed.scopeUri &&
                    renamed.matchesFileName(other.plan.fileName)
            }, Rejection.UNSAFE_DESTINATION)
            output.copy(plan = renamed)
        }

    /** Persist COPYING before the adapter opens the provider output. */
    fun beginCopy(expected: Long, outputId: UUID, attempt: Attempt): Update =
        editOutput(expected, outputId) { output ->
            need(status == JobStatus.ACTIVE && output.phase == Phase.STAGED, Rejection.WRONG_PHASE)
            need(attempt.destination.scopeUri == output.plan.scopeUri, Rejection.UNSAFE_DESTINATION)
            startAttempt(output, attempt)
        }

    /** Requires an explicit fresh destination. The unresolved prior attempt stays in history. */
    fun beginFreshCopy(expected: Long, outputId: UUID, uncertainAttempt: UUID, fresh: Attempt): Update =
        change(expected) {
            val output = outputs[outputId] ?: throw RejectedTransition(Rejection.MISSING)
            need((status == JobStatus.ACTIVE || status == JobStatus.CANCELED) &&
                output.phase == Phase.UNCERTAIN && output.currentAttempt?.id == uncertainAttempt,
                Rejection.WRONG_PHASE)
            if (status == JobStatus.CANCELED) {
                need(fresh.destination.scopeUri != requireNotNull(output.currentAttempt).destination.scopeUri,
                    Rejection.UNSAFE_DESTINATION)
            }
            val copying = startAttempt(output, fresh)
            replaced(mapOutputs { if (it.plan.id == outputId) copying else it },
                requested = if (status == JobStatus.CANCELED) JobStatus.CANCEL_REQUESTED else status)
        }

    fun markUncertain(expected: Long, outputId: UUID, attemptId: UUID): Update =
        editOutput(expected, outputId) { output ->
            need(output.phase == Phase.COPYING && output.currentAttempt?.id == attemptId, Rejection.WRONG_PHASE)
            output.copy(phase = Phase.UNCERTAIN)
        }

    /** A close acknowledgement is insufficient. The adapter must independently read the exact target. */
    fun verify(expected: Long, outputId: UUID, receipt: Publication): Update =
        editOutput(expected, outputId) { output ->
            need(output.phase == Phase.COPYING || output.phase == Phase.UNCERTAIN, Rejection.WRONG_PHASE)
            val attempt = requireNotNull(output.currentAttempt)
            need(attempt.id == receipt.attemptId && attempt.destination == receipt.destination &&
                output.stage?.bytes == receipt.independentlyRead, Rejection.EVIDENCE_MISMATCH)
            output.copy(phase = Phase.VERIFIED, publication = receipt)
        }

    /** A copy whose final acknowledgement is absent always recovers as uncertain. */
    fun recoverAfterInterruption(expected: Long): Update = change(expected) {
        if (outputs.values.none { it.phase == Phase.COPYING }) this else replaced(mapOutputs {
            if (it.phase == Phase.COPYING) it.copy(phase = Phase.UNCERTAIN) else it
        })
    }

    /** Stop new work and retain in-flight copies until their disposition is known. */
    fun cancel(expected: Long): Update = change(expected) {
        if (status != JobStatus.ACTIVE) this else replaced(mapOutputs {
            when (it.phase) {
                Phase.PLANNED, Phase.STAGED -> it.copy(phase = Phase.CANCELED)
                else -> it
            }
        }, requested = JobStatus.CANCEL_REQUESTED)
    }

    /** Resume only outputs canceled outside provider access. */
    fun resumeCanceled(expected: Long): Update = change(expected) {
        need(status == JobStatus.CANCELED, Rejection.WRONG_PHASE)
        replaced(mapOutputs {
            if (it.phase != Phase.CANCELED) it else
                it.copy(phase = if (it.stage == null) Phase.PLANNED else Phase.STAGED)
        }, requested = JobStatus.ACTIVE)
    }

    private fun startAttempt(output: Output, attempt: Attempt): Output {
        need(output.attempts.size < MAX_ATTEMPTS_PER_OUTPUT, Rejection.LIMIT)
        need(newId(attempt.id), Rejection.ID_COLLISION)
        val dest = attempt.destination
        need(items.none { it.source.uri == dest.uri } &&
            outputs.values.none { existing ->
                existing.plan.scopeUri == dest.uri || existing.attempts.any {
                    it.destination.uri == dest.uri || it.destination.objectKey == dest.objectKey
                }
            }, Rejection.UNSAFE_DESTINATION)
        return output.copy(phase = Phase.COPYING, attempts = immutable(output.attempts + attempt))
    }

    private fun newId(id: UUID): Boolean = id != jobId &&
        items.none { it.id == id || it.revisionId == id || it.source.id == id } &&
        outputs.values.none {
            it.plan.id == id || it.stage?.id == id || it.skippedDestinationSetup == id ||
                it.attempts.any { attempt -> attempt.id == id }
        }

    private inline fun editOutput(expected: Long, outputId: UUID, edit: (Output) -> Output): Update = change(expected) {
        val current = outputs[outputId] ?: throw RejectedTransition(Rejection.MISSING)
        val revised = edit(current)
        replaced(mapOutputs { if (it.plan.id == outputId) revised else it })
    }

    private inline fun change(expected: Long, next: () -> RegularBatchExport): Update {
        if (expected != revision) return Update.Rejected(Rejection.STALE)
        if (revision == Long.MAX_VALUE) return Update.Rejected(Rejection.LIMIT)
        return try {
            Update.Accepted(next())
        } catch (rejected: RejectedTransition) {
            Update.Rejected(rejected.reason)
        }
    }

    private fun storageFailure(output: Output): Boolean =
        output.phase == Phase.FAILED && output.failure == Failure.LOW_STORAGE &&
            output.attempts.isEmpty() && output.stage == null

    private fun mapOutputs(edit: (Output) -> Output): List<FrozenItem> =
        immutable(items.map { item -> item.copy(outputs = immutable(item.outputs.map(edit))) })

    private fun replaced(next: List<FrozenItem>, requested: JobStatus = status): RegularBatchExport {
        val settled = if (requested == JobStatus.CANCEL_REQUESTED &&
            next.none { item -> item.outputs.any { it.phase == Phase.COPYING } }) JobStatus.CANCELED else requested
        return RegularBatchExport(snapshot.copy(revision = revision + 1L, status = settled, items = next))
    }

    private class RejectedTransition(val reason: Rejection) : RuntimeException()

    companion object {
        const val MAX_ITEMS = 128
        const val MAX_OUTPUTS_PER_ITEM = 4
        const val MAX_ATTEMPTS_PER_OUTPUT = 4
        const val MAX_URI_BYTES = 4_096
        const val MAX_KEY_BYTES = 1_024
        const val MAX_STEM_BYTES = 200
        const val MAX_STAGE_BYTES = 256L * 1024 * 1024
        const val MAX_RECIPE_BYTES = RegularCatalog.MAX_RECIPE_BYTES
        const val MAX_RECIPE_ITEM_BYTES = RegularCatalog.MAX_RECIPE_CHARS * 4

        internal fun validNativeDelivery(settings: ExportSettings, format: ImageExportFormat): Boolean {
            val original = ExportSettings(format = format)
            return settings.format == format && settings.quality == original.quality &&
                (settings == original || settings.nativeDeliverySize() != null)
        }

        fun freeze(
            jobId: UUID, catalog: RegularCatalog, selections: List<Selection>, checkActive: () -> Unit = {}
        ): RegularBatchExport = freeze(jobId, catalog, selections, null, checkActive)

        fun freeze(
            jobId: UUID, catalog: RegularCatalog, selections: List<Selection>,
            numberedNames: RegularBatchNumberedNames?, checkActive: () -> Unit = {}
        ): RegularBatchExport {
            require(selections.size in 1..MAX_ITEMS) { "Select a bounded set of catalog items." }
            val items = selections.mapIndexed { index, requested ->
                checkActive()
                val item = requireNotNull(catalog.item(requested.itemId)) { "Catalog item is missing." }
                require(item.version == requested.itemVersion && item.head.id == requested.revisionId) {
                    "Catalog item changed before the batch was frozen."
                }
                require(requested.outputs.size in 1..MAX_OUTPUTS_PER_ITEM)
                val source = requireNotNull(catalog.sourceAsset(item.sourceAssetId))
                val outputs = requested.outputs.map {
                    val scope = requireNotNull(canonicalUri(it.scopeUri)) { "Choose a content destination." }
                    val stem = numberedNames?.stem(index + 1) ?: Normalizer.normalize(it.stem.trim(), Normalizer.Form.NFC)
                    require(validStem(stem)) { "The requested output name is invalid." }
                    val native = it.nativePng16 || it.nativeTiff16Profile != null
                    val usesRights = native || it.settings.format == ImageExportFormat.JPEG
                    val credit = item.metadata.creditLine?.takeIf { line ->
                        usesRights && it.embedCatalogCredit && line.isNotEmpty()
                    }
                    val copyright = item.metadata.copyrightNotice?.takeIf { notice ->
                        usesRights && it.embedCatalogCopyright && notice.isNotEmpty()
                    }
                    val nativeRights = if (native && (credit != null || copyright != null))
                        RegularJpegRights(creditLine = credit, copyrightNotice = copyright) else null
                    val titleCaption = if (it.embedCatalogTitleCaption && usesRights)
                        RegularCatalogXmp.TitleCaption(item.metadata.name, item.metadata.description) else null
                    val catalogMetadata = it.ordinaryCatalogOptions?.takeIf { options -> options.hasSelection }
                        ?.let { options ->
                            require(!native && source.precisionFormat == null &&
                                it.settings.format.supportsOrdinaryBatchCatalogMetadata) {
                                "Catalog metadata requires an ordinary 8-bit PNG or TIFF output."
                            }
                            val selectedCredit = item.metadata.creditLine?.takeIf { line ->
                                options.includeCredit && line.isNotEmpty()
                            }
                            val selectedCopyright = item.metadata.copyrightNotice?.takeIf { notice ->
                                options.includeCopyright && notice.isNotEmpty()
                            }
                            val selectedRights = if (selectedCredit != null || selectedCopyright != null)
                                RegularJpegRights(creditLine = selectedCredit, copyrightNotice = selectedCopyright) else null
                            val selectedText = if (options.includeTitleCaption)
                                RegularCatalogXmp.TitleCaption(item.metadata.name, item.metadata.description) else null
                            if (selectedRights != null || selectedText != null) RegularBatchCatalogMetadata(selectedRights, selectedText)
                            else null
                        }
                    Output(OutputPlan(
                        it.id, stem, scope, it.settings, numbered = numberedNames != null,
                        jpegCreditLine = if (native) null else credit,
                        displayP3Png = it.displayP3Png, nativePng16 = it.nativePng16,
                        nativeTiff16Profile = it.nativeTiff16Profile,
                        jpegCopyrightNotice = if (native) null else copyright, nativeRights = nativeRights,
                        jpegTitleCaption = titleCaption.takeUnless { native },
                        nativeTitleCaption = titleCaption.takeIf { native },
                        ordinaryCatalogMetadata = catalogMetadata
                    ))
                }
                FrozenItem(item.id, item.version, item.head.id, item.origin, source, item.head.recipe, outputs)
            }
            return adopt(Snapshot(jobId, 0L, JobStatus.ACTIVE, Rendering.REGULAR_SRGB_STRIP_INPUT_METADATA_V1,
                items, numberedNames), checkActive)
        }

        internal fun adopt(snapshot: Snapshot, checkActive: () -> Unit = {}): RegularBatchExport {
            require(snapshot.revision >= 0 && snapshot.items.size in 1..MAX_ITEMS && validId(snapshot.jobId))
            val firstSource = snapshot.items.first().source
            val precisionFormat = firstSource.precisionFormat
            val nativePrecision = precisionFormat != null
            val firstOutputs = snapshot.items.first().outputs
            val pairedNative = nativePrecision && firstOutputs.size == 2
            val firstPlan = firstOutputs.firstOrNull()?.plan
            val nativeTiff16Profile = (if (pairedNative) firstOutputs[1].plan else firstPlan)?.nativeTiff16Profile
            require(nativeTiff16Profile == null || firstSource.isRaw || precisionFormat?.supportsWorkingProfile() == true) {
                "Choose compatible native 16-bit or RAW Catalog originals for 16-bit TIFF."
            }
            val nativeDisplayP3 = nativePrecision && firstPlan?.displayP3Png == true
            require(!pairedNative || nativeTiff16Profile != null) {
                "A paired native batch requires one PNG16 and one TIFF16 output."
            }
            val sources = HashMap<UUID, RegularCatalog.SourceAsset>()
            val itemIndex = HashMap<UUID, FrozenItem>()
            val idSet = hashSetOf(snapshot.jobId)
            fun claim(id: UUID) = require(validId(id) && idSet.add(id)) { "Duplicate or invalid batch identity." }
            var recipeBytes = 0L
            val validatedRecipes = HashMap<String, Boolean>()
            for (item in snapshot.items) {
                checkActive()
                claim(item.id)
                claim(item.revisionId)
                itemIndex[item.id] = item
                val source = item.source
                require(item.version > 0L && source.byteLength > 0L && isDigest(source.sha256) &&
                    canonicalUri(source.uri) == source.uri &&
                    (source.precisionFormat == precisionFormat || firstSource.isRaw && source.isRaw)) {
                    "Invalid or unsupported catalog owner or source in batch."
                }
                val prior = sources.putIfAbsent(source.id, source)
                if (prior == null) claim(source.id) else require(prior == source) { "Conflicting batch source identity." }
                require(item.recipe.length in 1..RegularCatalog.MAX_RECIPE_CHARS)
                recipeBytes += item.recipe.toByteArray(Charsets.UTF_8).size
                require(recipeBytes <= MAX_RECIPE_BYTES)
                val compatibleRecipe = validatedRecipes.getOrPut(item.recipe) {
                    val doc = EditDocumentCodec.decode(item.recipe)
                    require(doc != null && EditDocumentCodec.encodeBounded(doc) == item.recipe) {
                        "Invalid or noncanonical frozen edit recipe."
                    }
                    !nativePrecision || doc.supportsPrecisionRecipe()
                }
                require(item.outputs.size in 1..MAX_OUTPUTS_PER_ITEM)
                if (nativePrecision) {
                    val expectedOutputs = if (pairedNative) 2 else 1
                    require(source.precisionIdentity() != null && compatibleRecipe &&
                        item.outputs.size == expectedOutputs) {
                        "Choose the same compatible output formats for each native photo."
                    }
                }
            }
            val originalUris = sources.values.mapTo(HashSet()) { it.uri }
            val scopeUris = snapshot.items.flatMap { it.outputs }.mapTo(HashSet()) { it.plan.scopeUri }
            val usedUris = HashSet<String>()
            val usedKeys = HashSet<String>()
            val outputFiles = HashSet<Pair<String, String>>()
            var copying = false
            var canceled = false
            var pending = false
            val items = snapshot.items.mapIndexed { index, item ->
                checkActive()
                verifyOrigin(item, itemIndex)
                val numberedStem = snapshot.numberedNames?.stem(index + 1)
                val outputs = item.outputs.mapIndexed { outputIndex, output ->
                    checkActive()
                    val plan = output.plan
                    claim(plan.id)
                    require(plan.settings.customSize == null || (plan.settings.preset == SocialPreset.ORIGINAL &&
                        (plan.settings.format.isOrdinaryRegularBatchOutput || plan.nativeTiff16Profile != null))) {
                        "Choose one supported custom output size per batch format."
                    }
                    require(validStem(plan.stem) && canonicalUri(plan.scopeUri) == plan.scopeUri &&
                        plan.settings.quality in 1..100) { "Invalid frozen export options." }
                    val credit = plan.jpegCreditLine
                    require(credit == null || (plan.settings.format == ImageExportFormat.JPEG &&
                        RegularJpegRights.validCredit(credit))) { "Invalid frozen JPEG credit." }
                    val copyright = plan.jpegCopyrightNotice
                    require(copyright == null || (plan.settings.format == ImageExportFormat.JPEG &&
                        RegularJpegRights.validCopyright(copyright))) { "Invalid frozen JPEG copyright." }
                    require(plan.jpegTitleCaption == null || (!plan.nativePrecision && plan.settings.format == ImageExportFormat.JPEG)) {
                        "Catalog title and caption require an ordinary JPEG output."
                    }
                    require(plan.nativeTitleCaption == null || plan.nativePrecision) {
                        "Invalid frozen 16-bit output title or caption."
                    }
                    require(plan.nativeRights == null || (plan.nativePrecision && plan.nativeRights.usageTerms == null)) {
                        "Invalid frozen 16-bit output rights."
                    }
                    require(plan.ordinaryCatalogMetadata == null ||
                        (!nativePrecision && !plan.nativePrecision && plan.settings.format.supportsOrdinaryBatchCatalogMetadata)) {
                        "Invalid frozen ordinary Catalog metadata."
                    }
                    require(!plan.displayP3Png || plan.settings.format == ImageExportFormat.PNG) {
                        "Display P3 batch output requires PNG."
                    }
                    val tiffProfile = nativeTiff16Profile.takeIf { !pairedNative || outputIndex == 1 }
                    val nativeFormat = if (tiffProfile == null) ImageExportFormat.PNG else ImageExportFormat.TIFF
                    require(plan.nativePng16 == (nativePrecision && tiffProfile == null) &&
                        plan.nativeTiff16Profile == tiffProfile && (!nativePrecision ||
                        (validNativeDelivery(plan.settings, nativeFormat) &&
                            plan.displayP3Png == (tiffProfile == null && nativeDisplayP3) && credit == null))) {
                        "Choose compatible PNG16 or TIFF16 output for typed Catalog photos."
                    }
                    require(plan.numbered == (numberedStem != null)) { "Mixed batch naming modes." }
                    require(numberedStem == null || plan.stem == numberedStem) {
                        "The frozen numbered batch filename is invalid."
                    }
                    require(plan.basenameOverride?.let { RegularBatchNumberedNames.readCanonical(it) != null } != false &&
                        outputFiles.add(plan.scopeUri to plan.fileName.lowercase(Locale.ROOT))) {
                        "The batch filename is invalid or duplicated."
                    }
                    output.stage?.let { claim(it.id) }
                    output.skippedDestinationSetup?.let { claim(it) }
                    require(output.attempts.size <= MAX_ATTEMPTS_PER_OUTPUT)
                    for ((index, attempt) in output.attempts.withIndex()) {
                        claim(attempt.id)
                        val dest = attempt.destination
                        require((index != 0 || dest.scopeUri == plan.scopeUri) &&
                            dest.uri !in originalUris && dest.uri !in scopeUris &&
                            usedUris.add(dest.uri) && usedKeys.add(dest.objectKey)) { "Unsafe batch destination history." }
                    }
                    validateOutput(output)
                    when (output.phase) {
                        Phase.COPYING -> copying = true
                        Phase.CANCELED -> canceled = true
                        Phase.PLANNED, Phase.STAGED -> pending = true
                        Phase.VERIFIED, Phase.UNCERTAIN, Phase.FAILED, Phase.SKIPPED -> Unit
                    }
                    output.copy(attempts = immutable(output.attempts))
                }
                item.copy(outputs = immutable(outputs))
            }
            require(when (snapshot.status) {
                JobStatus.ACTIVE -> !canceled
                JobStatus.CANCEL_REQUESTED -> copying && !pending
                JobStatus.CANCELED -> !copying && !pending
            }) { "Batch cancellation state is inconsistent." }
            checkActive()
            return RegularBatchExport(snapshot.copy(items = immutable(items)))
        }

        private fun verifyOrigin(item: FrozenItem, items: Map<UUID, FrozenItem>) {
            val seen = hashSetOf(item.id)
            var origin = item.origin
            while (origin is RegularCatalog.ItemOrigin.VirtualCopy) {
                val parentId = origin.sourceItemId
                require(validId(parentId) && seen.add(parentId)) { "Invalid virtual-copy lineage in batch." }
                val parent = items[parentId] ?: break
                require(parent.source == item.source) { "Conflicting virtual-copy source in batch." }
                origin = parent.origin
            }
        }

        private fun validateOutput(output: Output) {
            val stage = output.stage
            require(!output.plan.requiresSizeReceipt || stage == null || stage.pixelSize != null) {
                "This batch output must retain its independently checked dimensions."
            }
            require(stage?.pixelSize?.matches(output.plan) != false) {
                "The staged output dimensions differ from the frozen delivery size."
            }
            val attempt = output.currentAttempt
            val receipt = output.publication
            val skippedReservation = output.skippedDestinationSetup
            require(skippedReservation == null || (output.phase == Phase.SKIPPED && validId(skippedReservation)))
            val failedPreparation = output.phase == Phase.FAILED ||
                (output.phase == Phase.SKIPPED && skippedReservation == null)
            require(failedPreparation == (output.failure != null))
            require((output.phase == Phase.VERIFIED) == (receipt != null))
            require(when (output.phase) {
                Phase.PLANNED, Phase.FAILED -> stage == null && attempt == null
                Phase.SKIPPED -> if (skippedReservation == null) {
                    attempt == null && stage == null && output.failure != Failure.LOW_STORAGE
                } else stage != null
                Phase.STAGED -> stage != null && attempt == null
                Phase.CANCELED -> attempt == null
                Phase.COPYING, Phase.UNCERTAIN -> stage != null && attempt != null
                Phase.VERIFIED -> stage != null && attempt != null && receipt != null &&
                    attempt.id == receipt.attemptId && attempt.destination == receipt.destination &&
                    stage.bytes == receipt.independentlyRead
            }) { "Batch output state is inconsistent." }
        }

        private fun need(condition: Boolean, reason: Rejection) {
            if (!condition) throw RejectedTransition(reason)
        }

        private fun validId(id: UUID) = id.mostSignificantBits != 0L || id.leastSignificantBits != 0L
        private fun isDigest(digest: String) =
            digest.length == 64 && digest.all { it in '0'..'9' || it in 'a'..'f' }

        private fun validStem(stem: String): Boolean =
            validText(stem, MAX_STEM_BYTES) && stem.isNotBlank() && stem == stem.trim() &&
                !stem.endsWith('.') && Normalizer.isNormalized(stem, Normalizer.Form.NFC) &&
                stem.none { it in "<>:\"/\\|?*" }

        private fun validText(value: String, maxBytes: Int): Boolean =
            value.length in 1..maxBytes && value.none(Char::isISOControl) &&
                Charsets.UTF_8.newEncoder().canEncode(value) && value.toByteArray(Charsets.UTF_8).size <= maxBytes

        private fun canonicalUri(value: String): String? {
            if (!validText(value, MAX_URI_BYTES)) return null
            val uri = try {
                URI(value)
            } catch (_: URISyntaxException) {
                return null
            }
            if (!uri.scheme.equals("content", ignoreCase = true) || uri.isOpaque || uri.rawAuthority.isNullOrBlank() ||
                uri.rawFragment != null) return null
            return "content" + value.substring(uri.scheme.length)
        }

        private fun <T> immutable(values: List<T>): List<T> = Collections.unmodifiableList(values.toList())
    }
}
