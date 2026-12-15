package com.greenezone.gzphotoeditor.ui

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.greenezone.gzphotoeditor.editor.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

internal class PreparedRegularPhoto(
    val bitmap: Bitmap,
    val dimensions: Pair<Int, Int>,
    val preview: Bitmap,
    val precision: RegularDevelopSource? = null,
    val catalogIdentity: CatalogMediaIdentity? = null,
    val sourceIdentity: ProMaskSourceRef? = null
) {
    fun discard() {
        if (preview !== bitmap) preview.recycle()
        bitmap.recycle()
    }
}

/** Prepare a usable photo before a route or the old work can be replaced. */
internal suspend fun prepareRegularPhoto(
    resolver: ContentResolver,
    uri: Uri,
    edits: EditDocument?,
    verifiedContext: Context? = null,
    expectedSource: ProMaskSourceRef? = null,
    stickers: RegularStickerBitmaps? = null,
    allowUnverifiedFallback: Boolean = false
): PreparedRegularPhoto {
    require(edits?.precisionLens?.calibrationProfile == null) {
        "Lens calibration requires a matching high-bit source."
    }
    require(edits == null || (edits.precisionPerspective.straighten == 0f &&
        edits.precisionWhiteBalance.isNeutral && edits.precisionTone.isNeutral && edits.precisionCurve.isNeutral &&
        edits.precisionSaturation.isNeutral && edits.precisionComponentCurves.isNeutral &&
        edits.precisionColorMixer.isNeutral)) {
        "High-bit adjustments require a verified precision source."
    }
    var decoded: Bitmap? = null
    var rendered: Bitmap? = null
    var transferred = false
    try {
        var sourceIdentity: ProMaskSourceRef? = null
        val (bitmap, dimensions) = withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            if (verifiedContext != null) {
                val checked = try {
                    ProMaskSource.snapshot(verifiedContext, uri, expectedSource) { job.ensureActive() }.use { source ->
                        source.requireOrdinarySdrColor { job.ensureActive() }
                        source.decode(ImagePipeline.PREVIEW_MAX_EDGE, 2_000_000L) { job.ensureActive() }
                    }
                } catch (color: PrecisionPng16.UnsupportedOpenColorSignal) {
                    throw color
                } catch (tooLarge: ProMaskSource.TooLarge) {
                    if (expectedSource != null) throw tooLarge
                    null
                } catch (failure: IOException) {
                    if (!allowUnverifiedFallback || expectedSource != null) throw failure
                    null
                }
                if (checked != null) {
                    decoded = checked.bitmap
                    sourceIdentity = checked.source
                    return@withContext checked.bitmap to (checked.source.size.width to checked.source.size.height)
                }
            }
            resolver.openInputStream(uri)?.use { source ->
                PrecisionPng16.requireOrdinarySdrColor(source) { job.ensureActive() }
            }
            var header: Pair<Int, Int>? = null
            val input = ImagePipeline.decode(resolver, uri, ImagePipeline.PREVIEW_MAX_EDGE, 2_000_000L) { w, h ->
                header = w to h
            }
            decoded = input
            input to checkNotNull(header)
        }
        val preview = if (edits != null && (edits.privacy.isNotEmpty() || edits.creative.stickers.isNotEmpty())) {
            withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                ImagePipeline.renderWithStickers(bitmap, edits, stickers) { job.ensureActive() }.also { rendered = it }
            }
        } else bitmap
        currentCoroutineContext().ensureActive()
        val prepared = PreparedRegularPhoto(bitmap, dimensions, preview, sourceIdentity = sourceIdentity)
        transferred = true
        return prepared
    } finally {
        if (!transferred) {
            if (rendered !== decoded) rendered?.recycle()
            decoded?.recycle()
        }
    }
}

internal suspend fun openPrecisionForPicker(
    context: Context, uri: Uri, format: RegularPrecisionFormat
): RegularPrecisionSource.OpenResult = withContext(Dispatchers.IO) {
    val job = currentCoroutineContext()
    val stream = context.contentResolver.openInputStream(uri) ?: error("The photo source cannot be opened.")
    stream.use {
        when (format) {
            RegularPrecisionFormat.PNG16 -> RegularPrecisionSource.openForPicker(it) { job.ensureActive() }
            RegularPrecisionFormat.TIFF16 -> RegularTiffSource.openForPicker(it) { job.ensureActive() }
            else -> error("This precision format does not offer source profile assignment.")
        }
    }
}

internal suspend fun preparePrecisionPhoto(
    context: Context,
    uri: Uri,
    edits: EditDocument?,
    expected: RegularPrecisionSource.Identity? = null,
    format: RegularPrecisionFormat = RegularPrecisionFormat.PNG16,
    onPreparationStage: ((String) -> Unit)? = null
): PreparedRegularPhoto {
    val source = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext()
        onPreparationStage?.invoke("Original open started")
        val stream = context.contentResolver.openInputStream(uri) ?: error("The photo source cannot be opened.")
        stream.use {
            onPreparationStage?.invoke("Source decode and identity check started")
            RegularDevelopSource.open(it, format, expected) { job.ensureActive() }
        }
    }
    onPreparationStage?.invoke("Source decoded and verified")
    return prepareDecodedPrecisionPhoto(context, source, edits, onPreparationStage)
}

internal suspend fun prepareDecodedPrecisionPhoto(
    context: Context, source: RegularDevelopSource, edits: EditDocument?,
    onPreparationStage: ((String) -> Unit)? = null
): PreparedRegularPhoto {
    var original: Bitmap? = null
    var preview: Bitmap? = null
    var transferred = false
    try {
        val recipe = edits ?: EditDocument()
        require(recipe.supportsPrecisionRecipe())
        withContext(Dispatchers.Default) {
            val job = currentCoroutineContext()
            val neutral = recipe == EditDocument()
            if (!neutral && source is RegularRawCameraSource && recipe.hasExposureOnlyPrecisionDevelop()) {
                onPreparationStage?.invoke("Combined neutral and edited previews started")
                val (untouched, adjusted) = source.neutralAndEditedProxies(
                    ImagePipeline.PREVIEW_MAX_EDGE, recipe.grade.exposure
                ) { job.ensureActive() }
                original = untouched.previewBitmap()
                job.ensureActive()
                preview = adjusted.previewBitmap()
                onPreparationStage?.invoke("Combined neutral and edited previews ready")
            } else {
                onPreparationStage?.invoke("Neutral preview started")
                original = precisionDisplay(source, 0f) { job.ensureActive() }
                onPreparationStage?.invoke("Neutral preview ready")
                preview = if (neutral) original else {
                    onPreparationStage?.invoke("Edited preview started")
                    precisionDisplay(source, recipe, context.cacheDir) { job.ensureActive() }.also {
                        onPreparationStage?.invoke("Edited preview ready")
                    }
                }
            }
        }
        currentCoroutineContext().ensureActive()
        val prepared = PreparedRegularPhoto(checkNotNull(original),
            source.identity.width to source.identity.height, checkNotNull(preview), source)
        transferred = true
        return prepared
    } finally {
        if (!transferred) {
            if (preview !== original) preview?.recycle()
            original?.recycle()
        }
    }
}

internal fun precisionDisplay(
    source: RegularDevelopSource, exposure: Float, checkActive: () -> Unit
): Bitmap {
    return precisionDisplay(source, EditDocument(grade = Grade(exposure = exposure)), null, checkActive)
}

private fun precisionDisplay(
    source: RegularDevelopSource, document: EditDocument, scratchDirectory: File?, checkActive: () -> Unit
): Bitmap {
    val proxy = source.developedProxy(ImagePipeline.PREVIEW_MAX_EDGE, document, checkActive,
        scratchDirectory = scratchDirectory)
    return proxy.previewBitmap()
}

private fun PrecisionPng16.DisplayProxy.previewBitmap(): Bitmap =
    Bitmap.createBitmap(straightArgb, width, height, Bitmap.Config.ARGB_8888)

internal fun NativeWorkState.supportsPrecisionBring(): Boolean {
    val active = regular ?: return true
    if (active.precision == null) return true
    if (!active.precisionFormat.supportsWorkingProfile()) return false
    return if (pro != null && link?.derivative?.uri == active.uri) {
        if (link?.isLayeredPrecision == true) ProPrecisionBridge.supportsLayeredFinish(active.document)
        else ProPrecisionBridge.supportsLinkedFinish(active.document)
    } else {
        ProPrecisionBridge.supportsLinkedFinish(active.document.copy(precisionProfile = RegularProfileEdits()))
    }
}

/** Rebind only the verified placement. Companion drafts and history keep their logical owners. */
internal fun NativeWorkState.relinkTypedOriginal(layer: ProLayer, alias: Uri): NativeWorkState {
    require(mode == NativeWorkMode.PRO && alias.scheme == "content")
    val work = requireNotNull(pro)
    val reference = requireNotNull(layer.precisionPng16)
    require(work.document.layers.any { it == layer })
    val placement = requireNotNull(layer.nativePlacementId)
    val oldUri = layer.uri
    val newUri = alias.toString()
    if (oldUri == newUri) return this

    fun relocate(document: ProDocument): ProDocument = ProPrecisionBridge.rebindTypedPhoto(document, layer, alias)

    fun relocateHistory(entry: ProHistoryEntry): ProHistoryEntry = entry.copy(
        document = relocate(entry.document), resetDocument = entry.resetDocument?.let(::relocate)
    )

    val companion = if (link?.ownedPlacementId == placement && link?.derivative == null) {
        val photo = requireNotNull(regular)
        require(photo.uri.toString() == oldUri && photo.precision == ProPrecisionBridge.typedIdentity(reference) &&
            photo.precisionFormat == reference.sourceFormat)
        photo.copy(uri = alias, sourceRevision = photo.sourceRevision + 1)
    } else regular

    val relocatedPro = work.copy(
        document = relocate(work.document), sourceRevision = work.sourceRevision + 1,
        entry = work.entry?.let(::relocate), reset = work.reset?.let(::relocate),
        baselines = work.baselines.mapValues { (_, b) ->
            b.copy(entryDocument = relocate(b.entryDocument), savedDocument = b.savedDocument?.let(::relocate))
        },
        history = work.history.copy(
            undo = work.history.undo.map(::relocateHistory), redo = work.history.redo.map(::relocateHistory)
        )
    )
    return copy(regular = companion, pro = relocatedPro)
}

/**
 * Reconstruct a validated continuation using the host's authenticated original. The caller owns
 * the prepared handle after success and must acknowledge or release it.
 */
internal suspend fun prepareLinkedProContinuation(
    store: NativeWorkStore,
    archive: LinkedProProjectFile.Continuation,
    verifiedOriginal: Uri,
    relocatedParent: ProDocument
): NativeWorkResult<NativeWorkPrepared> {
    val invalid = NativeWorkResult.Failed(NativeWorkFailure.INVALID)
    val archivedLayer = archive.opacityParent.layers.singleOrNull() ?: return invalid
    val placement = archivedLayer.nativePlacementId ?: return invalid
    val layerId = archivedLayer.layerId ?: return invalid
    val selectedLayerId = archive.selectedLayerId
    val neutral = EditDocument()
    val exposure = archive.exposure
    if (verifiedOriginal.scheme != "content" || verifiedOriginal.authority.isNullOrEmpty() ||
        verifiedOriginal.authority == Uri.parse(archivedLayer.uri).authority ||
        archivedLayer.precisionPng16 == null ||
        relocatedParent != ProPrecisionBridge.rebindTypedPhoto(archive.opacityParent, archivedLayer, verifiedOriginal) ||
        relocatedParent.linkedFinishes.isNotEmpty() || !ProPrecisionBridge.supportsExposure(exposure) ||
        exposure == neutral || (selectedLayerId != null && selectedLayerId != layerId)
    ) return invalid

    val reset = ProPrecisionBridge.rebindTypedPhoto(archive.reset, archivedLayer, verifiedOriginal)
    val origin = ProPrecisionBridge.rebindTypedPhoto(archive.originPro, archivedLayer, verifiedOriginal)
    val sourceUri = verifiedOriginal.toString()
    if (reset.layers.singleOrNull()?.uri != sourceUri || origin.layers.singleOrNull()?.uri != sourceUri)
        return invalid

    var undelivered: NativeWorkPrepared? = null
    try {
        // Take ownership of every handle on IO before returning across a dispatcher boundary.
        val result = withContext<NativeWorkResult<NativeWorkPrepared>>(Dispatchers.IO) {
            val derivative = when (val staged = store.stageDerivative(
                relocatedParent, requiredPrecisionProfile = RegularWorkingProfile.SRGB
            )) {
                is NativeWorkResult.Ok -> staged.value
                is NativeWorkResult.Failed -> return@withContext staged
            }
            var stagedFinish: ProLinkedFinishRef? = null
            try {
                val expected = archive.expectedDerivative
                if (derivative.sha != expected.source.sha256 || derivative.bytes != expected.source.bytes ||
                    derivative.size != expected.source.size || derivative.hasAlpha != archive.expectedDerivativeHasAlpha ||
                    derivative.precisionPng16 != expected
                ) return@withContext invalid

                val finish = when (val staged = store.stageFinish(relocatedParent, derivative, exposure)) {
                    is NativeWorkResult.Ok -> staged.value
                    is NativeWorkResult.Failed -> return@withContext staged
                }
                stagedFinish = finish
                val current = relocatedParent.copy(linkedFinishes = listOf(finish))
                val ownerId = UUID.randomUUID().toString()
                val target = selectedLayerId?.let { NativeProViewTarget.Leaf(it) } ?: NativeProViewTarget.None
                val state = NativeWorkState(
                    id = UUID.randomUUID().toString(),
                    mode = NativeWorkMode.PRO,
                    regular = NativeRegularState(
                        ownerId = UUID.randomUUID().toString(),
                        sourceId = derivative.sha,
                        sourceRevision = 0,
                        contentRevision = 0,
                        uri = derivative.uri,
                        document = exposure,
                        entry = exposure,
                        clean = exposure,
                        reset = neutral,
                        history = EditHistory(),
                        savedRef = null,
                        precision = ProPrecisionBridge.typedIdentity(expected)
                    ),
                    pro = NativeProState(
                        ownerId = ownerId,
                        document = current,
                        documentEstablished = true,
                        contentRevision = 0,
                        sourceRevision = 0,
                        selectedLayer = 0,
                        saveTarget = ProSaveTarget().withNativeOwner(ownerId),
                        nextWorkId = 1,
                        entry = current,
                        reset = reset,
                        baselines = mapOf(0L to ProWorkBaseline(current)),
                        history = ProHistory(),
                        settledContext = NativeProViewContext(0, 0, 0, target, NativeProContextTool.LAYERS)
                    ),
                    link = NativeWorkLink(
                        ownedPlacementId = placement,
                        derivative = derivative,
                        regularInput = derivative.size,
                        precisionProfile = RegularWorkingProfile.SRGB
                    )
                )
                store.prepareLinkedProContinuation(state, origin).also {
                    if (it is NativeWorkResult.Ok) undelivered = it.value
                }
            } finally {
                withContext(NonCancellable) {
                    stagedFinish?.let { store.release(it) }
                    store.release(derivative)
                }
            }
        }
        currentCoroutineContext().ensureActive()
        undelivered = null
        return result
    } finally {
        undelivered?.let { prepared ->
            withContext(NonCancellable) { store.release(prepared) }
        }
    }
}

/** Only stages immutable inputs. The host acknowledges the route after rechecking both owners. */
internal suspend fun prepareBring(
    store: NativeWorkStore,
    resolver: ContentResolver,
    from: NativeWorkState,
    onDerivative: (NativeDerivativeRef) -> Unit,
    onFinish: (ProLinkedFinishRef) -> Unit
): NativeWorkResult<NativeWorkState> {
    if (from.mode == NativeWorkMode.PRO) {
        val pro = from.pro ?: return NativeWorkResult.Failed(NativeWorkFailure.UNAVAILABLE)
        val precisionProfile = from.link?.precisionProfile
        val derivative = when (val staged = store.stageDerivative(pro.document, requiredPrecisionProfile = precisionProfile)) {
            is NativeWorkResult.Ok -> staged.value
            is NativeWorkResult.Failed -> return staged
        }
        onDerivative(derivative)
        // Identical PNG bytes can represent different native Pro revisions. Only an exact
        // derivative can retain a Regular recipe that has not already been folded into Pro.
        val regular = from.regular?.takeIf {
            it.uri == derivative.uri && from.link?.derivative == derivative
        } ?: NativeRegularState(
            ownerId = UUID.randomUUID().toString(),
            sourceId = derivative.sha,
            sourceRevision = 0,
            contentRevision = 0,
            uri = derivative.uri,
            document = EditDocument(),
            entry = EditDocument(),
            clean = EditDocument(),
            reset = EditDocument(),
            history = EditHistory(),
            savedRef = null,
            precision = derivative.precisionPng16?.let(ProPrecisionBridge::typedIdentity)
        )
        val layered = ProPrecisionBridge.isLayeredPrecision(pro.document)
        val singlePlacement = pro.document.layers.singleOrNull()?.takeIf { it.precisionPng16 != null }?.nativePlacementId
        val link = (from.link ?: NativeWorkLink()).copy(
            ownedPlacementId = if (layered) null else from.link?.ownedPlacementId ?: singlePlacement,
            derivative = derivative, regularInput = derivative.size,
            precisionProfile = precisionProfile ?: pro.document.layers.firstNotNullOfOrNull { it.precisionPng16?.profile }
        )
        return NativeWorkResult.Ok(from.copy(mode = NativeWorkMode.REGULAR, regular = regular, link = link))
    }

    val regular = from.regular ?: return NativeWorkResult.Failed(NativeWorkFailure.UNAVAILABLE)
    val precision = regular.precision
    if (!from.supportsPrecisionBring()) return NativeWorkResult.Failed(NativeWorkFailure.INVALID)
    val pro = from.pro
    val derivative = from.link?.derivative
    if (pro != null && derivative != null && regular.uri == derivative.uri) {
        val activePro = if (regular.document == EditDocument()) pro else {
            val finish = when (val staged = store.stageFinish(pro.document, derivative, regular.document)) {
                is NativeWorkResult.Ok -> staged.value
                is NativeWorkResult.Failed -> return staged
            }
            onFinish(finish)
            // The active Regular finish is now a native revision in Pro. A later
            // unedited return has a new neutral Regular recipe over its rendering.
            val updated = pro.document.copy(linkedFinishes = pro.document.linkedFinishes + finish)
            pro.copy(document = updated, contentRevision = pro.contentRevision + 1,
                history = pro.history.checkpoint(
                    ProHistoryEntry(pro.document, pro.reset, pro.selectedLayer, pro.saveTarget),
                    ProHistoryEntry(updated, pro.reset, pro.selectedLayer, pro.saveTarget)))
        }
        return NativeWorkResult.Ok(from.copy(mode = NativeWorkMode.PRO, pro = activePro))
    }

    val initial = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext()
        val verified = precision?.let {
            ProPrecisionBridge.open(resolver, regular.uri, it, format = regular.precisionFormat) { job.ensureActive() }
        }
        val precisionRef = verified?.let {
            ProPrecisionBridge.photoRef(
                it.identity, requireNotNull(it.inputWorkingProfile()), regular.document.precisionProfile, it.format
            )
        }
        val source = precisionRef?.source?.size ?: ProImageGeometry.sourceSize(resolver, regular.uri)
        val edits = if (precisionRef == null) regular.document
            else regular.document.copy(precisionProfile = RegularProfileEdits())
        val editedSize = ProImageGeometry.editedSize(source, edits)
        val original = ProLayer(regular.uri.toString(), name = "Original photo", precisionPng16 = precisionRef).withNewLayerId()
        val input = ProImageGeometry.recordImport(original, source)
        val placed = ProImageGeometry.bind(input.copy(edits = edits), source)
        val canvas = ProDocument(layers = listOf(placed), background = ProBackground.TRANSPARENT,
            sourceAspectRatio = editedSize.aspect, canvasSize = editedSize)
        val created = canvas.copy(sourceCanvasSetup = ProCanvasSetup.from(canvas))
        val reset = created.copy(layers = listOf(input))
        Triple(created, reset, input.nativePlacementId)
    }
    val ownerId = UUID.randomUUID().toString()
    val saveTarget = ProSaveTarget(nativeOwnerId = ownerId)
    val handoff = NativeProState(
        ownerId = ownerId,
        document = initial.first,
        documentEstablished = true,
        contentRevision = 0,
        sourceRevision = 0,
        selectedLayer = 0,
        saveTarget = saveTarget,
        nextWorkId = 1,
        // The import is the Pro entry, while Reset still uses retained source media.
        // A dirty Regular companion remains dirty and is retained across ordinary Back.
        entry = initial.first,
        reset = initial.second,
        baselines = mapOf(0L to ProWorkBaseline(initial.first)),
        history = ProHistory()
    )
    val link = (from.link ?: NativeWorkLink()).copy(ownedPlacementId = initial.third,
        precisionProfile = initial.first.layers.single().precisionPng16?.profile)
    return NativeWorkResult.Ok(from.copy(mode = NativeWorkMode.PRO, pro = handoff, link = link))
}

internal data class RegularProSwitchRequest(
    val source: NativeWorkState,
    val destination: NativeWorkMode,
    val displaced: NativeWorkState?,
    val regularOwner: String,
    val regularRevision: Long,
    val proOwner: String,
    val proRevision: Long
) {
    val hasWork: Boolean get() = if (source.mode == NativeWorkMode.REGULAR)
        source.regular != null else source.pro != null
}

internal fun NativeWorkMode.workspace(): WorkspaceMode =
    if (this == NativeWorkMode.PRO) WorkspaceMode.PRO else WorkspaceMode.PHOTO

internal fun nativeWorkMessage(reason: NativeWorkFailure): String = when (reason) {
    NativeWorkFailure.STALE -> "The work changed. Start the action again."
    NativeWorkFailure.UNAVAILABLE -> "A required source or saved revision is unavailable."
    NativeWorkFailure.INVALID -> "The working session could not be verified."
    NativeWorkFailure.LIMIT -> "This work needs more local storage or memory than the workspace allows."
    NativeWorkFailure.STORAGE -> "Could not record this work on the phone. Current work is still open."
}

internal data class PreparedNamedWorkspace(
    val ref: NamedProjectRef,
    val work: NativeWorkPrepared,
    val photo: PreparedRegularPhoto?,
    val catalog: NativeWorkCatalog? = null
)

internal fun NativeProState.nativeOwnerKey(): String =
    saveTarget.nativeOwnerId ?: (ownerId + "/" + saveTarget.workId)
