package com.greenezone.gzphotoeditor.ui

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.util.concurrent.atomic.AtomicBoolean

internal enum class ProTransform(val title: String) {
    SIZE("Size"), HORIZONTAL("X"), VERTICAL("Y"), ROTATE("Rotate")
}

internal class ProLayerEditOwner(
    val document: ProDocument,
    val history: ProHistory,
    val index: Int,
    val layer: ProLayer,
    val workId: Long,
    val revision: Long
)

private data class ProAddPhotoRequest(
    val token: WorkspaceOperationToken,
    val document: ProDocument,
    val precision: Boolean
)

@Composable
private fun rememberProAddPhotoRequest() = remember { mutableStateOf<ProAddPhotoRequest?>(null) }

private fun canAddPrecisionPhoto(work: ProDocument): Boolean {
    if (work.layers.size >= ProMath.MAX_LAYERS || work.linkedFinishes.isNotEmpty()) return false
    val layer = work.layers.firstOrNull() ?: return false
    val photo = layer.precisionPng16 ?: return false
    if (work.layers.size > 1) return runCatching { ProPrecisionBridge.layeredBridgeSize(work, photo.profile) }.isSuccess
    val roots = work.layerTree?.roots
    val flat = roots == null || (roots.singleOrNull() as? ProLayerNode.Layer)?.let {
        it.id == layer.layerId && it.clippingBase == null
    } == true
    return work.canvasSize == photo.source.size && work.background == ProBackground.TRANSPARENT && flat
}

@Composable
private fun ProAddPhotoButtons(available: Boolean, canAddPrecision: Boolean, add: (Boolean) -> Unit) {
    TextButton(enabled = available, onClick = { add(false) }) {
        Text("Add Photo", color = EditorMint)
    }
    if (canAddPrecision) {
        TextButton(enabled = available, onClick = { add(true) }) {
            Text("Add 16-bit photo", color = EditorMint)
        }
    }
}

@Composable
private fun ProAddPhotoPicker(
    request: ProAddPhotoRequest?,
    consume: (ProAddPhotoRequest) -> Boolean,
    isCurrent: (ProAddPhotoRequest) -> Boolean,
    setBusy: (Boolean) -> Unit,
    publishOrdinary: (ProAddPhotoRequest, List<ProLayer>) -> Boolean,
    publish: (ProAddPhotoRequest, ProDocument) -> Unit,
    showNotice: (String) -> Unit
) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val ordinaryPicker = key(request?.token?.operationId) {
        rememberLauncherForActivityResult(
            ActivityResultContracts.PickMultipleVisualMedia(ProMath.MAX_LAYERS)
        ) addResult@{ uris ->
            val owner = request ?: return@addResult
            if (owner.precision || !consume(owner)) return@addResult
            if (!isCurrent(owner)) {
                showNotice("The document changed. Images were not added.")
                return@addResult
            }
            val remaining = ProMath.MAX_LAYERS - owner.document.layers.size
            if (uris.isNotEmpty() && remaining > 0) {
                scope.launch {
                    setBusy(true)
                    try {
                        val layers = withContext(Dispatchers.IO) {
                            uris.take(remaining).mapIndexed { index, uri ->
                                try {
                                    resolver.takePersistableUriPermission(
                                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                } catch (_: SecurityException) {}
                                ProImageGeometry.recordImport(ProLayer(
                                    uri = uri.toString(), name = "Image " + (owner.document.layers.size + index + 1)
                                ).withNewLayerId(), ProImageGeometry.sourceSize(resolver, uri))
                            }
                        }
                        if (!isCurrent(owner)) {
                            showNotice("The document changed. Images were not added.")
                            return@launch
                        }
                        if (layers.isNotEmpty() && !publishOrdinary(owner, layers)) return@launch
                        val skipped = uris.size - layers.size
                        if (skipped > 0) showNotice(
                            "Added " + layers.size + (if (layers.size == 1) " photo" else " photos") +
                                " · skipped " + skipped + (if (skipped == 1) " photo" else " photos") +
                                " (" + ProMath.MAX_LAYERS + " layers maximum)."
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        showNotice("Cannot open image: " + (failure.message ?: "permission missing"))
                    } finally {
                        setBusy(false)
                    }
                }
            }
        }
    }
    val changed = "The document changed. The 16-bit photo was kept out of the layer stack."
    val precisionPicker = key(request?.token?.operationId) {
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) result@{ uri ->
            val owner = request ?: return@result
            if (!owner.precision || !consume(owner) || uri == null) return@result
            if (!isCurrent(owner)) {
                showNotice(changed)
                return@result
            }
            scope.launch {
                setBusy(true)
                try {
                    val reference = requireNotNull(owner.document.layers.first().precisionPng16)
                    val size = reference.source.size
                    val layerNumber = owner.document.layers.size + 1
                    val layer = withContext(Dispatchers.IO) {
                        val job = currentCoroutineContext()
                        val checkActive = { job.ensureActive() }
                        require(uri.scheme == "content" && !uri.authority.isNullOrBlank())
                        try {
                            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        } catch (_: SecurityException) {}
                        val source = requireNotNull(resolver.openInputStream(uri)) {
                            "The selected photo could not be read."
                        }.buffered().use { input ->
                            input.mark(Int.SIZE_BYTES)
                            val signature = DataInputStream(input).readInt()
                            input.reset()
                            val opened = when (signature) {
                                0x89504e47.toInt() -> RegularPrecisionSource.openForPicker(input, checkActive)
                                0x49492a00, 0x4d4d002a -> RegularTiffSource.openForPicker(input, checkActive)
                                else -> throw IllegalArgumentException("Choose a tagged 16-bit PNG or TIFF photo.")
                            }
                            (opened as? RegularPrecisionSource.OpenResult.Opened)?.source
                                ?: throw IllegalArgumentException(
                                    "Assign a profile in Regular before adding this untagged photo.")
                        }
                        require(source.identity.width == size.width && source.identity.height == size.height) {
                            "Choose a 16-bit photo with the same canvas dimensions."
                        }
                        val input = requireNotNull(source.inputWorkingProfile()) {
                            "Choose a tagged sRGB or Display P3 photo."
                        }
                        val conversion = reference.profile.takeUnless { it == input }
                        val captured = ProPrecisionBridge.photoRef(source.identity, input,
                            RegularProfileEdits(convertedTo = conversion), source.format)
                        ProImageGeometry.recordImport(ProLayer(uri.toString(), name = "Image $layerNumber",
                            precisionPng16 = captured).withNewLayerId(), size)
                    }
                    if (!isCurrent(owner)) {
                        showNotice(changed)
                        return@launch
                    }
                    val next = requireNotNull(ProMath.insert(owner.document, layer)) {
                        "The selected photo does not fit this layer stack."
                    }
                    ProPrecisionBridge.layeredBridgeSize(next, reference.profile)
                    publish(owner, next)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: OutOfMemoryError) {
                    showNotice("There is not enough memory to verify the selected 16-bit photo.")
                } catch (failure: Exception) {
                    showNotice(failure.message ?: "Could not verify the selected 16-bit photo.")
                } finally {
                    setBusy(false)
                }
            }
        }
    }
    LaunchedEffect(request?.token?.operationId) {
        val owner = request ?: return@LaunchedEffect
        try {
            if (owner.precision) precisionPicker.launch(arrayOf("image/png", "image/tiff", "image/x-tiff"))
            else ordinaryPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: Exception) {
            if (consume(owner)) showNotice("Could not open the image picker.")
        }
    }
}

@Composable
private fun ProWorkspaceDialogs(content: @Composable () -> Unit) {
    content()
}

private class ProSelectionInteraction(session: ProWorkspaceSession) {
    val maskTarget = mutableStateOf(ProEditableMaskTarget.CONTENT)
    val maskView = mutableStateOf(ProEditableMaskView.COMPOSITE)
    val maskBrush = mutableStateOf(ProEditableMaskBrush())
    val maskPreparation = mutableStateOf<ProLayerEditOwner?>(null)
    val maskStroke = mutableStateOf<ProMaskStrokeDraft?>(null)
    val colorRangeRefinementReview = mutableStateOf<ProColorRangeRefinementReview?>(null, referentialEqualityPolicy())
    val colorRangeRefinementApply = mutableStateOf<ProColorRangeRefinementReview?>(null, referentialEqualityPolicy())
    val maskCorrectionReview = mutableStateOf<ProMaskCorrectionReview?>(null, referentialEqualityPolicy())
    val maskCorrectionApply = mutableStateOf<ProMaskCorrectionApply?>(null)
    val selectionKind = mutableStateOf(session.selectionKind)
    val selectionStart = mutableStateOf<BrushPoint?>(null)
    val draftSelection = mutableStateOf<ProSelection?>(null)
    val compoundSelection = mutableStateOf<ProCompoundSelection?>(null)
    val polygonSelection = mutableStateOf<ProPolygonAuthoring?>(null)
    val selectionCombine = mutableStateOf(ProSelectionCombine.REPLACE)
    val showSavedSelections = mutableStateOf(false)
    val showSavedColorRanges = mutableStateOf(false)
    val colorRangeNameEdit = mutableStateOf<ProColorRangeNameEdit?>(null)
    val colorRangeRecall = mutableStateOf<ProColorRangeRecall?>(null)
    val colorRangeOwner = mutableStateOf<ProLayerEditOwner?>(null)
    val colorRangeFrame = mutableStateOf<ProColorRangeFrame?>(null)
    val colorRangePreview = mutableStateOf<ProColorRangePreview?>(null)
    val colorRangeApplying = mutableStateOf<ProColorRangePreview?>(null)
    val colorRangePicks = mutableStateOf<List<ProColorRangePick>>(emptyList())
    val colorRangeSettings = mutableStateOf(ProColorRangeSettings())
    val colorRangeOperation = mutableStateOf(ProColorRangeOperation.ADD)
    val colorRangeOverlay = mutableStateOf(true)
    val colorRangeMessage = mutableStateOf<String?>(null)
    val showRefinement = mutableStateOf(false)
    val refinementEpoch = mutableLongStateOf(0L)
    val refinementSpec = mutableStateOf(ProSelectionRefinementSpec())
    val refinementPreview = mutableStateOf<ProRefinementPreview?>(null)
    val channelEdit = mutableStateOf<ProSavedSelectionEdit?>(null)
    val selectionBeforeDrag = mutableStateOf<ProSelection?>(null)
}

@Composable
private fun rememberProSelectionInteraction(session: ProWorkspaceSession): ProSelectionInteraction =
    remember { ProSelectionInteraction(session) }

private class ProLiquifyInteraction {
    var showLiquify by mutableStateOf(false)
    var liquifyOpening by mutableStateOf<ProLayerEditOwner?>(null)
    var liquifyBinding by mutableStateOf<ProLiquifyBinding?>(null)
    var liquifyStroke by mutableStateOf<ProLiquifyDraft?>(null)
    var liquifyApplying by mutableStateOf<ProLiquifyApplication?>(null)
    var liquifyStrokeReview by mutableStateOf<ProLiquifyStrokeReview?>(null)
    var liquifyStrengthEdit by mutableStateOf<ProLiquifyStrengthEdit?>(null)
    var liquifyBrush by mutableStateOf(ProLiquifyBrush())
    var liquifyArea by mutableStateOf<Pair<ProLiquifyBinding, ProLiquifyRegion>?>(null)
    var liquifyAreaCapture by mutableStateOf<ProLiquifyAreaCapture?>(null)
    var showLiquifyProtection by mutableStateOf(true)
    var liquifyProtectionPreview by mutableStateOf<ProLiquifyProtectionPreview?>(null)
    var liquifyMessage by mutableStateOf<String?>(null)
    var retextureEdit by mutableStateOf<ProRetextureEdit?>(null)
    var retextureGesture by mutableStateOf<ProRetextureGesture?>(null)
    var retextureApplying by mutableStateOf<ProRetextureApplication?>(null)
    var retextureMessage by mutableStateOf<String?>(null)
}

@Composable
private fun rememberProLiquifyInteraction(): ProLiquifyInteraction = remember { ProLiquifyInteraction() }

@Composable
private fun ProLiquifySourceEffects(
    context: Context,
    liquifyState: ProLiquifyInteraction,
    onOpened: (ProLayerEditOwner, ProMaskSourceRef) -> Unit,
    onApplied: (ProLiquifyApplication, Boolean) -> Unit
) {
    val publishOpened by rememberUpdatedState(onOpened)
    val publishApplied by rememberUpdatedState(onApplied)
    LaunchedEffect(liquifyState.liquifyOpening) {
        val owner = liquifyState.liquifyOpening ?: return@LaunchedEffect
        val layer = owner.layer
        try {
            val source = withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                ProMaskSource.verify(context, layer, layer.boundPhotoSource()) {
                    job.ensureActive()
                }
            }
            if (liquifyState.liquifyOpening === owner) publishOpened(owner, source)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (liquifyState.liquifyOpening === owner) liquifyState.liquifyMessage = "Could not verify the original photo for Liquify."
        } finally {
            if (liquifyState.liquifyOpening === owner) liquifyState.liquifyOpening = null
        }
    }

    LaunchedEffect(liquifyState.liquifyApplying) {
        val apply = liquifyState.liquifyApplying ?: return@LaunchedEffect
        val layer = apply.owner.layer
        try {
            val changes = withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                ProMaskSource.verify(context, layer, apply.binding.source) {
                    job.ensureActive()
                }
                when (apply) {
                    is ProLiquifyApplication.Add ->
                        (apply.draft.brush.mode == ProLiquifyMode.PUSH && apply.draft.region == null) ||
                            ProLiquifyWarp.create(apply.record) { job.ensureActive() }.lastStrokeChanged
                    is ProLiquifyApplication.Remove -> {
                        apply.record?.takeIf { it.strokes.isNotEmpty() }?.let {
                            ProLiquifyWarp.create(it) { job.ensureActive() }
                        }
                        true
                    }
                    is ProLiquifyApplication.Strength -> true
                }
            }
            if (liquifyState.liquifyApplying !== apply) return@LaunchedEffect
            liquifyState.liquifyApplying = null
            publishApplied(apply, changes)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            if (liquifyState.liquifyApplying === apply) liquifyState.liquifyMessage = when (apply) {
                is ProLiquifyApplication.Add -> "There is not enough memory to apply this stroke."
                is ProLiquifyApplication.Remove -> "There is not enough memory to remove this stroke."
                is ProLiquifyApplication.Strength -> "There is not enough memory to update this stroke."
            }
        } catch (_: Exception) {
            if (liquifyState.liquifyApplying === apply) {
                liquifyState.liquifyMessage = when (apply) {
                    is ProLiquifyApplication.Remove -> "Could not verify the original photo. The stroke was kept."
                    is ProLiquifyApplication.Strength -> "Could not verify the original photo. The strength is unchanged."
                    is ProLiquifyApplication.Add -> if (!apply.draft.brush.mode.usesSinglePoint)
                        "Could not verify the original photo. The ${apply.draft.brush.mode.label.lowercase()} was canceled."
                    else "Could not verify the original photo. The stroke was canceled."
                }
            }
        } finally {
            if (liquifyState.liquifyApplying === apply) liquifyState.liquifyApplying = null
        }
    }
}

private data class ProSubjectDefringeEdit(
    val owner: ProLayerEditOwner,
    val settings: ProSubjectDefringe?,
    val after: Boolean = true,
    val token: Any = Any()
)

private data class ProSubjectOpacityEdit(
    val owner: ProLayerEditOwner, val settings: ProSubjectOpacity?,
    val after: Boolean = true, val token: Any = Any(),
    val refining: Boolean = false, val refinement: ProSubjectMatteRefinement? = null
)

private data class ProCloneDonorPosition(
    val workId: Long, val sourceRevision: Long, val target: ProCloneTarget,
    val point: ProMaskPoint, val marker: BrushPoint
)

private data class ProCloneDonor(
    val position: ProCloneDonorPosition, val source: ProMaskSourceRef, val stack: ProCloneStackSample.Verified? = null
)

private data class ProCloneDonorRequest(
    val owner: ProLayerEditOwner, val position: ProCloneDonorPosition, val stack: ProCloneStackSample? = null
)

private data class ProCloneAlignment(
    val donor: ProCloneDonor, val anchor: ProMaskPoint, val document: ProDocument,
    val history: ProHistory, val revision: Long
)

private data class ProContinuousCloneGesture(
    val owner: ProLayerEditOwner,
    val kind: ProAuthoredRepairKind,
    val donor: ProCloneDonor?,
    val target: ProCloneTarget,
    val brush: ProCloneBrush,
    val canvasWidth: Int,
    val canvasHeight: Int,
    val points: List<ProMaskPoint>,
    val exceedsBudget: Boolean = false,
    val alignedDestination: ProMaskPoint? = null
)

private data class ProContinuousCloneCapture(
    val gesture: ProContinuousCloneGesture, val id: String,
    val selection: ProMaskStroke, val stroke: ProCloneStroke?
)

private data class ProCubicGesture(
    val owner: ProLayerEditOwner,
    val editing: ProCubicEditing,
    val artboardToLocal: ProProjectiveMap,
    val width: Int,
    val height: Int,
    val accepted: Boolean = false
)

private class ProEffectMaskEditor(
    val layerId: String, val workId: Long, val sourceRevision: Long, val effectId: String, val maskId: String
)

private data class ProEffectMaskRequest(val owner: ProLayerEditOwner, val effectId: String)

private class ProEffectMaskRangeCopy(
    val editor: ProEffectMaskEditor, val owner: ProLayerEditOwner, val effect: ProEffectInstance,
    val mask: ProPaintedEffectMask
)

private class ProEffectMaskBaseEdit(
    val editor: ProEffectMaskEditor,
    val owner: ProLayerEditOwner,
    val effect: ProEffectInstance,
    val mask: ProPaintedEffectMask,
    val range: ProEffectMaskRange
) {
    val pose = range.fixedAttachment?.resolve(owner.layer) ?: ProMaskArtboardPose.photo(owner.layer)
    val linkedRange = range.linkKeepingPosition(owner.layer, owner.document.canvasAspectRatio)

    fun fixedAt(next: ProMaskArtboardPose) = range.copy(
        fixedAttachment = ProPaintedMaskAttachment(owner.document.canvasAspectRatio, next),
        fixedBaseMirrored = range.mirroredIn(owner.layer)
    )
}

private const val FIXED_EFFECT_MASK_GEOMETRY_NOTICE =
    "Link the filter mask base to its photo before changing this geometry."

@Composable
private fun ProLayerTransformActions(
    layer: ProLayer, artboardAspect: Float, enabled: Boolean, allowFixedPerspective: Boolean,
    onAdvanced: () -> Unit, onFlip: (ProLayer) -> Unit
) {
    if (layer.canFlipFilterPhoto(artboardAspect)) {
        val mounted = rememberProDialogMount(layer)
        TextButton(enabled = enabled, onClick = { if (mounted.get()) onFlip(layer) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-transform-filter-photo-flip-x")) {
            Text("Flip photo horizontally")
        }
    }
    if (ProLayerPrecision.supports(layer) && !layer.hasFixedEffectMaskBase &&
        (layer.paintedMask?.attachment == null || allowFixedPerspective)) {
        TextButton(enabled = enabled, onClick = onAdvanced,
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-advanced-transform-open")) {
            Text("Advanced transform")
        }
    } else if (layer.hasFixedEffectMaskBase || layer.paintedMask?.attachment != null) {
        Text(when {
            layer.hasLinkedEffectMaskBase -> "Use Reset and link to photo in the filter mask before using advanced transforms."
            layer.hasFixedEffectMaskBase -> "Link the filter mask base to its photo before using advanced transforms."
            else -> "Reset mask placement in Mask to use advanced transforms."
        },
            color = EditorMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 14.dp))
    }
}

private data class ProEffectMaskStroke(
    val editor: ProEffectMaskEditor, val owner: ProLayerEditOwner, val brush: ProEditableMaskBrush,
    val projection: ProPaintedMaskProjection, val width: Int, val height: Int, val points: List<ProMaskPoint>,
    val pressureSamples: List<Int>?
)

private class ProEffectMaskInteraction {
    val editor = mutableStateOf<ProEffectMaskEditor?>(null)
    val request = mutableStateOf<ProEffectMaskRequest?>(null)
    val rangeCopy = mutableStateOf<ProEffectMaskRangeCopy?>(null)
    val baseEdit = mutableStateOf<ProEffectMaskBaseEdit?>(null)
    val stroke = mutableStateOf<ProEffectMaskStroke?>(null)
    val brush = mutableStateOf(ProEditableMaskBrush(radius = .08f, softness = 0f))
}

@Composable
private fun rememberProEffectMaskInteraction(): ProEffectMaskInteraction =
    remember { ProEffectMaskInteraction() }

@Composable
private fun visibleProEffectMaskBaseEdit(
    interaction: ProEffectMaskInteraction,
    owns: (ProEffectMaskBaseEdit) -> Boolean
): ProEffectMaskBaseEdit? {
    val pending = interaction.baseEdit.value
    val shown = pending?.takeIf(owns)
    LaunchedEffect(pending, shown) {
        if (pending != null && interaction.baseEdit.value === pending && !owns(pending)) {
            interaction.baseEdit.value = null
        }
    }
    return shown
}

@Composable
private fun ProEffectMaskBasePositionDialog(
    edit: ProEffectMaskBaseEdit?,
    interaction: ProEffectMaskInteraction,
    onApply: (ProEffectMaskBaseEdit, ProEffectMaskRange) -> Unit
) {
    if (edit == null) return
    ProFixedMaskPositionDialog(
        owner = edit,
        pose = edit.pose,
        enabled = true,
        onDismiss = { if (interaction.baseEdit.value === edit) interaction.baseEdit.value = null },
        onApply = { onApply(edit, edit.fixedAt(it)) },
        title = "Position filter mask base",
        allowRotation = true,
        tagPrefix = "pro-effect-mask-base-position",
        allowUnchanged = edit.range.fixedAttachment?.linked != false,
        onReset = if (edit.range.fixedAttachment != null) {
            { onApply(edit, edit.range.copy(fixedAttachment = null, fixedBaseMirrored = false)) }
        } else null,
        onLinkKeepingPosition = edit.linkedRange?.let { linked -> { onApply(edit, linked) } },
        positionUnavailable = if (edit.pose.scale !in .1f..2f) {
            "To fix this base independently, scale the photo until the base is between 10% and 200%."
        } else null
    )
}

private class ProColorRangeFrame(
    val owner: ProLayerEditOwner, val source: ProMaskSourceRef, val argb: IntArray, val maskId: String
)

private data class ProColorRangePreview(val frame: ProColorRangeFrame, val coverage: ProColorRangeMask)

private data class ProRefinementPreview(
    val owner: ProSelectionRefinementTarget,
    val spec: ProSelectionRefinementSpec,
    val original: ProCompoundSelection,
    val recipe: ProCompoundSelection
)

private data class ProCanvasSizeEdit(
    val document: ProDocument, val workId: Long, val revision: Long, val resample: Boolean = false
)

private const val SUBJECT_GUIDE_RADIUS = .035f

private data class ProLiquifyBinding(
    val layerId: String, val placementId: String, val workId: Long, val sourceRevision: Long,
    val source: ProMaskSourceRef
)

private data class ProLiquifyDraft(
    val owner: ProLayerEditOwner, val binding: ProLiquifyBinding, val brush: ProLiquifyBrush,
    val width: Int, val height: Int, val points: List<ProMaskPoint>, val region: ProLiquifyRegion?
)

private data class ProLiquifyAreaCapture(
    val owner: ProLayerEditOwner, val binding: ProLiquifyBinding, val first: ProMaskPoint? = null
)

private data class ProLiquifyStrokeReview(
    val owner: ProLayerEditOwner, val binding: ProLiquifyBinding, val original: ProLiquifyRecord
)

private data class ProLiquifyStrengthEdit(
    val review: ProLiquifyStrokeReview, val stroke: ProLiquifyStroke,
    val strength: Int = stroke.strength, val after: Boolean = false,
    val draft: ProLayerEditDraft? = null, val token: Any = Any()
)

private sealed interface ProLiquifyApplication {
    val owner: ProLayerEditOwner
    val binding: ProLiquifyBinding
    val record: ProLiquifyRecord?

    data class Add(val draft: ProLiquifyDraft, override val record: ProLiquifyRecord) : ProLiquifyApplication {
        override val owner get() = draft.owner
        override val binding get() = draft.binding
    }

    data class Remove(
        val review: ProLiquifyStrokeReview, override val record: ProLiquifyRecord?
    ) : ProLiquifyApplication {
        override val owner get() = review.owner
        override val binding get() = review.binding
    }

    data class Strength(val edit: ProLiquifyStrengthEdit, val frame: ProLayerEditFrame) : ProLiquifyApplication {
        override val owner get() = edit.review.owner
        override val binding get() = edit.review.binding
        override val record get() = requireNotNull(frame.draft.layer.liquify)
    }
}

private data class ProRetextureEdit(
    val owner: ProLayerEditOwner, val binding: ProLiquifyBinding, val material: ProMaterialRetexture,
    val paints: Boolean = true, val radius: Float = .14f, val before: Boolean = false
) {
    val retainedMaterial get() = material.takeIf { it.hasCoverage }
    val changed get() = retainedMaterial != owner.layer.liquify?.material
}

private data class ProRetextureGesture(
    val edit: ProRetextureEdit, val width: Int, val height: Int, val points: List<ProMaskPoint>
)

private data class ProRetextureApplication(val edit: ProRetextureEdit, val draft: ProLayerEditDraft)
private data class ProLiquifyProtectionPreview(
    val record: ProLiquifyRecord, val owner: ProLiquifyBinding, val bitmap: Bitmap
)

private class ProSubjectFrame(
    val owner: ProLayerEditOwner,
    val basis: ProSubjectBasis,
    val size: ProPixelSize,
    val pixels: IntArray,
    val maskId: String
)

private data class ProSubjectGuideStroke(
    val frame: ProSubjectFrame,
    val startingGuidance: ProSubjectGuidance,
    val projection: ProPaintedMaskProjection,
    val width: Int,
    val height: Int,
    val kind: ProSubjectHintKind,
    val points: List<ProMaskPoint>
)

private data class ProLayerEditDraft(
    val owner: ProLayerEditOwner,
    val layer: ProLayer,
    val sliderControl: Any? = null,
    val previewDocument: ProDocument? = null
)

private data class ProMaskCorrectionReview(
    val owner: ProLayerEditOwner,
    val mask: ProPaintedMask,
    val previousView: ProEditableMaskView,
    val index: Int? = null,
    val draft: ProLayerEditDraft? = null,
    val after: Boolean = false,
    val issue: String? = null
)

private class ProMaskCorrectionApply(val review: ProMaskCorrectionReview)

private data class ProFillReview(
    val owner: ProLayerEditOwner,
    val original: ProAuthoredClone,
    val operation: ProCloneOperation? = null,
    val draft: ProLayerEditDraft? = null,
    val after: Boolean = false,
    val strength: Int? = null,
    val hardness: Float? = null,
    val kind: ProAuthoredRepairKind = ProAuthoredRepairKind.FILL
)

private class ProFillApplication(val review: ProFillReview)

private data class ProCloneDonorReview(
    val owner: ProLayerEditOwner, val original: ProAuthoredClone, val kind: ProAuthoredRepairKind,
    val operation: ProCloneOperation? = null, val raw: ProLayerEditDraft? = null,
    val replacement: ProLayerEditDraft? = null, val after: Boolean = false, val issue: String? = null,
    val stack: ProCloneStackSample.Verified? = null
)

private sealed interface ProCloneDonorReviewWork {
    val review: ProCloneDonorReview

    class Prepare(override val review: ProCloneDonorReview, val operation: ProCloneOperation,
                  val plan: ProCloneStackSample) : ProCloneDonorReviewWork
    class Capture(override val review: ProCloneDonorReview, val plan: ProCloneDonorResample) : ProCloneDonorReviewWork
    class HealCapture(override val review: ProCloneDonorReview, val plan: ProHealDonorRevise) : ProCloneDonorReviewWork
    class Apply(override val review: ProCloneDonorReview) : ProCloneDonorReviewWork
}

private data class ProHierarchySelection(
    val original: ProDocument,
    val editable: ProDocument,
    val targets: Set<ProHierarchyTarget> = emptySet()
) {
    val visibilityActionOwner = Any()
}

private data class ProArrangementRequest(
    val selection: ProHierarchySelection, val history: ProHistory, val workId: Long,
    val revision: Long, val action: ProArrangementAction
)

private data class ProPolygonAuthoring(
    val owner: ProLayerEditOwner,
    val selection: ProCompoundSelection,
    val mode: ProSelectionCombine,
    val draft: ProPolygonSelectionDraft = ProPolygonSelectionDraft(),
    val error: String? = null
)

private fun ProSelectionCombine.forCombinedCoverage(): ProSelectionCombine =
    if (this == ProSelectionCombine.REPLACE) ProSelectionCombine.ADD else this

private sealed interface ProColorRangeRefinementTarget {
    val source: ProMaskSourceRef
    val spec: ProColorRangeRefinement?
    fun replace(layer: ProLayer, spec: ProColorRangeRefinement?): ProLayer?

    class Photo(val mask: ProPaintedMask, val previousView: ProEditableMaskView) : ProColorRangeRefinementTarget {
        override val source: ProMaskSourceRef get() = mask.source
        override val spec: ProColorRangeRefinement? get() = mask.colorRangeRefinement

        override fun replace(layer: ProLayer, spec: ProColorRangeRefinement?): ProLayer =
            layer.copy(paintedMask = mask.copy(colorRangeRefinement = spec))
    }

    class Filter(
        val editor: ProEffectMaskEditor,
        val effect: ProEffectInstance,
        private val mask: ProPaintedEffectMask,
        private val range: ProEffectMaskRange
    ) : ProColorRangeRefinementTarget {
        override val source: ProMaskSourceRef get() = mask.source
        override val spec: ProColorRangeRefinement get() = range.refinement

        override fun replace(layer: ProLayer, spec: ProColorRangeRefinement?): ProLayer? {
            val refinement = spec ?: return null
            val updatedMask = mask.copy(refinedRange = range.copy(refinement = refinement))
            val stack = layer.effectStack?.replace(effect.copy(paintedMask = updatedMask)) ?: return null
            return layer.copy(effectStack = stack)
        }
    }
}

private data class ProColorRangeRefinementReview(
    val owner: ProLayerEditOwner,
    val target: ProColorRangeRefinementTarget,
    val draft: ProLayerEditDraft,
    val spec: ProColorRangeRefinement? = target.spec,
    val after: Boolean = true,
    val error: String? = null
) {
    val changed: Boolean get() = spec != target.spec
}

private class ProColorRangeRecall(val range: ProSavedColorRange, val frame: ProColorRangeFrame)

private data class ProColorRangeNameEdit(
    val review: ProColorRangePreview,
    val name: String = "",
    val error: String? = null,
    val pending: ProSavedColorRanges? = null
)

private data class ProSavedSelectionEdit(
    val document: ProDocument,
    val workId: Long,
    val revision: Long,
    val channelId: String?,
    val recipe: ProCompoundSelection?,
    val name: String,
    val error: String? = null
)

private data class ProGroupEdit(
    val original: ProDocument,
    val id: String,
    val workId: Long,
    val revision: Long
)

private data class ProGroupMaskStroke(
    val owner: ProGroupEdit,
    val mask: ProGroupMask,
    val brush: ProEditableMaskBrush,
    val points: List<ProMaskPoint>,
    val pressureSamples: List<Int>?
) {
    fun maskedGroup(): ProGroupMask? {
        val pressure = pressureSamples?.takeUnless { it.all { sample -> sample == 255 } }
        if (pressure?.all { it == 0 } == true) return null
        return mask.append(ProMaskStroke(
            points, brush.radius, brush.coverage, brush.hardness, pressureSamples = pressure, flowPercent = brush.flowPercent
        ))
    }
}

private data class ProLayerEditFrame(val draft: ProLayerEditDraft, val bitmap: Bitmap)

private data class ProSpatialEffectOpening(val owner: ProLayerEditOwner, val displacementAxis: ProDisplacementAxis?)
private data class ProInsetBevelDraft(val owner: ProLayerEditOwner, val effectId: String)
private data class ProInsetBevelApply(
    val edit: ProInsetBevelDraft, val draft: ProLayerEditDraft, val source: ProMaskSourceRef
)

private data class ProMaskStrokeDraft(
    val owner: ProLayerEditOwner,
    val mask: ProPaintedMask,
    val brush: ProEditableMaskBrush,
    val projection: ProPaintedMaskProjection,
    val width: Int,
    val height: Int,
    val points: List<ProMaskPoint>,
    val pressureSamples: List<Int>? = null
)

private data class ProBrushDraft(
    val id: Long, val layer: Int, val stroke: InkStroke, val dynamics: ProBrushDynamics? = null
)
private data class ProBrushFrame(val draftId: Long, val bitmap: Bitmap)
private data class ProEffectActionOwner(
    val document: ProDocument,
    val history: ProHistory,
    val token: WorkspaceOperationToken,
    val ids: Set<String>,
    val hierarchy: ProHierarchySelection?,
    val group: ProLayerNode.Group?
)

private data class ProEffectActionState(
    val owner: ProEffectActionOwner,
    val dialog: ProEffectActionDialogModel
)

private data class ProSubjectOutlineRequest(
    val owner: ProLayerEditOwner,
    val guideId: String? = null,
    val hideGuide: Boolean = true
)

private data class ProSubjectBackgroundRequest(
    val owner: ProLayerEditOwner,
    val subjectId: String,
    val token: WorkspaceOperationToken
)

private data class ProSaveRequest(
    val name: String,
    val document: ProDocument,
    val session: ProWorkspaceSession,
    val token: WorkspaceOperationToken,
    val intent: ProjectSaveIntent
)

private sealed interface ProDestination {
    data object Back : ProDestination
    data class Switch(val mode: WorkspaceMode) : ProDestination
    data object NewCanvas : ProDestination
    data object OpenPhoto : ProDestination
    data class ImportLayered(val format: ProLayeredFormat) : ProDestination
    data class OpenProject(val name: String) : ProDestination
    data class ReplaceImage(val index: Int, val layer: ProLayer) : ProDestination
    data class RelinkOriginal(val id: String, val source: ProMaskSourceRef) : ProDestination
    data class RelinkTypedOriginal(val layer: ProLayer) : ProDestination
}
private data class ProRetainedReplacement(val document: ProDocument, val index: Int, val layer: ProLayer)

private const val ProReplaceTargetRefusal =
    "The selected image is locked or unavailable in the work being kept. Current work kept."

private sealed interface ProLayeredImportReview {
    val format: ProLayeredFormat
    val notes: List<ProOraRecordNote>

    data class Details(
        override val format: ProLayeredFormat,
        override val notes: List<ProOraRecordNote>
    ) : ProLayeredImportReview

    class Pending(
        override val format: ProLayeredFormat,
        val departure: ProDepartureRequest,
        opened: ProLayeredOpened
    ) : ProLayeredImportReview {
        override val notes = opened.notes
        private var staged: ProLayeredOpened? = opened

        // The UI thread transfers the prepared sources to one teardown or confirmation.
        fun take(): ProLayeredOpened? = staged.also { staged = null }
    }
}
private data class ProLinkedOriginalsRequest(
    val departure: ProDepartureRequest,
    val plan: LinkedProProjectFile.Plan
) {
    val relinking: Boolean get() = departure.destination is ProDestination.RelinkOriginal
}
private enum class ProDepartureStage { PROMPT, READY, PICKER, LOADING, SAVING }
private data class ProDepartureRequest(
    val token: WorkspaceOperationToken,
    val document: ProDocument,
    val session: ProWorkspaceSession,
    val destination: ProDestination,
    val discard: Boolean = false
)

private const val PRO_VIEW_FALLBACK_NOTICE =
    "Saved selection is unavailable. Showing Layers."

internal data class ProWorkspaceSession(
    val documentEstablished: Boolean = false,
    val selectedLayer: Int = 0,
    val section: ProSection = ProSection.LAYERS,
    val transform: ProTransform = ProTransform.SIZE,
    val viewport: ProViewport = ProViewport(),
    val viewportAspect: Float = 1f,
    val history: ProHistory = ProHistory(),
    val resetDocument: ProDocument? = null,
    val chromeVisible: Boolean = true,
    val panelExpanded: Boolean = true,
    val brushColor: Int = 0xFF96E5C2.toInt(),
    val brushSize: Float = .012f,
    val brushOpacity: Float = 1f,
    val eraserMode: Boolean = false,
    val selectionKind: ProSelectionKind = ProSelectionKind.RECTANGLE,
    val retouchKind: ProRetouchKind = ProRetouchKind.CLONE,
    val retouchRadius: Float = .04f,
    val retouchStrength: Float = 1f,
    val saveTarget: ProSaveTarget = ProSaveTarget(),
    val nextWorkId: Long = 1,
    val entryDocument: ProDocument? = null,
    val baselines: Map<Long, ProWorkBaseline> = emptyMap(),
    val ownerId: String = java.util.UUID.randomUUID().toString(),
    val contentRevision: Long = 0,
    val sourceRevision: Long = 0,
    val layerPropertiesOpen: Boolean = false,
    val brushDynamicsEnabled: Boolean = false,
    val brushSettings: ProBrushSettings = ProBrushSettings(),
    val brushStylusTilt: Boolean = false,
    val moveGuideSnap: Boolean = false,
    val artboardRulers: Boolean = false,
    val initialNotice: String? = null,
    val settledContext: NativeProViewContext? = null,
    val settledContextDocument: ProDocument? = null,
    val checkpointBinding: ProCheckpointBinding? = null
)

/** Process-local proof that the document and its complete session were composed together.
 * An equal recipe installed from another root must earn its own binding. */
internal class ProCheckpointBinding(private val document: ProDocument, session: ProWorkspaceSession) {
    private val ownerId = session.ownerId
    private val nativeOwner = session.nativeOwnerKey()
    private val workId = session.saveTarget.workId
    private val contentRevision = session.contentRevision
    private val sourceRevision = session.sourceRevision

    fun matches(candidate: ProDocument, session: ProWorkspaceSession): Boolean =
        document === candidate && ownerId == session.ownerId && nativeOwner == session.nativeOwnerKey() &&
            workId == session.saveTarget.workId && contentRevision == session.contentRevision &&
            sourceRevision == session.sourceRevision

    override fun equals(other: Any?): Boolean = other is ProCheckpointBinding &&
        document === other.document && ownerId == other.ownerId && nativeOwner == other.nativeOwner &&
        workId == other.workId && contentRevision == other.contentRevision && sourceRevision == other.sourceRevision

    override fun hashCode(): Int = java.util.Objects.hash(
        System.identityHashCode(document), ownerId, nativeOwner, workId, contentRevision, sourceRevision)
}

internal fun ProWorkspaceSession.isCheckpointReadyFor(document: ProDocument): Boolean =
    checkpointBinding?.matches(document, this) == true

internal data class ProNamedSaveOutcome(
    val result: ProjectSaveResult,
    val awaitWorkingRecovery: (suspend (ProWorkspaceSession) -> NativeWorkFailure?)? = null
)

internal data class ProInlineSaveAcknowledgement(
    val ownerKey: String,
    val previousTarget: NamedProjectRef?,
    val capturedDocument: ProDocument,
    val saved: NamedProjectRef
)

internal fun ProWorkspaceSession.nativeOwnerKey(): String =
    saveTarget.nativeOwnerId ?: (ownerId + "/" + saveTarget.workId)

/** Used by the parent coordinator while this workspace is inactive. */
internal fun ProWorkspaceSession.baseline(document: ProDocument): ProDocument =
    baselines[saveTarget.workId]?.cleanDocument ?: entryDocument ?: document

internal fun ProWorkspaceSession.isDirty(document: ProDocument): Boolean = document != baseline(document)

internal fun ProWorkspaceSession.discarded(document: ProDocument): Pair<ProDocument, ProWorkspaceSession> {
    val clean = baseline(document)
    return clean to copy(
        history = ProHistory(),
        selectedLayer = selectedLayer.coerceIn(0, clean.layers.lastIndex.coerceAtLeast(0)),
        contentRevision = contentRevision + if (clean != document) 1 else 0,
        sourceRevision = sourceRevision + if (clean.layers.map { it.uri } != document.layers.map { it.uri }) 1 else 0
    )
}

internal fun ProWorkspaceSession.saved(document: ProDocument, ref: NamedProjectRef): ProWorkspaceSession {
    require(ref.kind == ProjectKind.PRO)
    val target = saveTarget.copy(name = ref.name, savedRef = ref)
    val matchingWork = (history.undo + history.redo).filter {
        it.saveTarget.savedRef?.id == ref.id
    }.map { it.saveTarget.workId }.toSet() + saveTarget.workId
    val nextBaselines = baselines.toMutableMap()
    matchingWork.forEach { work ->
        val previous = nextBaselines[work]
        nextBaselines[work] = ProWorkBaseline(
            previous?.entryDocument ?: entryDocument ?: document, document
        )
    }
    return copy(saveTarget = target, baselines = nextBaselines,
        history = history.bindSavedProject(target), entryDocument = entryDocument ?: document)
}

/** Keep the independent tool decks in separate generated Compose methods. */
@Composable
private fun ProToolDeckContent(content: @Composable () -> Unit) {
    content()
}

private const val ProInvalidSaveContent =
    "This project cannot be saved with its current content. Return to edits and correct the project before saving again. " +
        "Your current work and previous save are kept."

private class ProOriginalSaveFailure(message: String) : IllegalStateException(message)

private fun verifyProManagedOriginals(
    context: Context,
    document: ProDocument,
    resetDocument: ProDocument?,
    checkActive: () -> Unit
) {
    val originals = (document.layers + resetDocument?.layers.orEmpty())
        .filter { it.kind == ProLayerKind.IMAGE }
        .distinctBy { it.uri to it.boundPhotoSource() }
    for (layer in originals) {
        ProOraSourceStore.verifySource(context, Uri.parse(layer.uri), layer.boundPhotoSource(), checkActive)
    }
}

/** True independently editable bitmap/vector/adjustment layer workspace. */
@Composable
fun ProWorkspaceScreen(
    document: ProDocument,
    onDocument: (ProDocument) -> Unit,
    onBack: () -> Unit,
    onSwitch: (WorkspaceMode) -> Unit
) {
    var session by remember { mutableStateOf(ProWorkspaceSession()) }
    ProWorkspaceScreenContent(
        document = document,
        onDocument = onDocument,
        onBack = onBack,
        onSwitch = onSwitch,
        session = session,
        onSession = { session = it }
    )
}

private class ProProjectDialogState(initialNotice: String?) {
    val busy = mutableStateOf(false)
    val exporting = mutableStateOf(false)
    val notice = mutableStateOf(initialNotice.orEmpty())
    val showExport = mutableStateOf(false)
    val exportSettings = mutableStateOf(ExportSettings())
    val layeredExportReview = mutableStateOf<ProOraPreparedExport?>(null)
    val packageReviewOwner = mutableStateOf<WorkspaceOperationToken?>(null)
    val layeredReviewFailure = mutableStateOf<String?>(null)
    val layeredImportReview = mutableStateOf<ProLayeredImportReview?>(null)
    val linkedOriginalsRequest = mutableStateOf<ProLinkedOriginalsRequest?>(null)
    val exportJournalReady = mutableStateOf(false)
    val pendingExport = mutableStateOf<PendingExport?>(null)
    val exportLaunchId = mutableStateOf<String?>(null)
    var exportRecoveryOpening by mutableStateOf<Any?>(null)
        private set
    var showExportRecovery: Boolean
        get() = exportRecoveryOpening != null
        set(shown) {
            if (shown != showExportRecovery) exportRecoveryOpening = if (shown) Any() else null
        }
    val exportFailure = mutableStateOf<String?>(null)
    val exportRecoveryUnavailable = mutableStateOf<String?>(null)
    val showSave = mutableStateOf(false)
    val showProjects = mutableStateOf(false)
    val pendingSavedDelete = mutableStateOf<NamedProjectRef?>(null)
    val confirmDelete = mutableStateOf(false)
    val deleteError = mutableStateOf<String?>(null)
    val draftName = mutableStateOf("")
    val pendingReplace = mutableStateOf<ProSaveRequest?>(null)
    val saveError = mutableStateOf<String?>(null)
    val saveRejectedTarget = mutableStateOf<ProSaveRequest?>(null)
    val saveRejectedReason = mutableStateOf<ProjectSaveFailure?>(null)
    val openError = mutableStateOf<String?>(null)
    val savedNames = mutableStateOf<List<String>>(emptyList())
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProWorkspaceScreenContent(
    document: ProDocument,
    onDocument: (ProDocument) -> Unit,
    onBack: () -> Unit,
    onSwitch: (WorkspaceMode) -> Unit,
    session: ProWorkspaceSession,
    onSession: (ProWorkspaceSession) -> Unit,
    onRequestRegularTransfer: ((ProDocument, ProWorkspaceSession) -> Unit)? = null,
    onRevokeWorkingSession: (suspend (String) -> Boolean)? = null,
    saveCapturedProject: (suspend (ProjectSaveIntent, ProDocument, ProWorkspaceSession) -> ProNamedSaveOutcome)? = null,
    prepareOpenedNamedProject: (suspend (NamedProject<ProStore.SavedProject>) -> Boolean)? = null,
    onOpenedNamedProject: ((NamedProject<ProStore.SavedProject>, ProWorkspaceSession) -> Unit)? = null,
    workingDrafts: List<Pair<String, String>> = emptyList(),
    onOpenWorkingDraft: ((String, ProDocument, ProWorkspaceSession) -> Unit)? = null,
    linkedDraftDirty: Boolean = false,
    inlineSaveAcknowledgement: ProInlineSaveAcknowledgement? = null,
    onInlineSaveAcknowledged: (ProInlineSaveAcknowledgement) -> Unit = {},
    linkedPortableLineage: Boolean = false,
    typedRelinkAvailable: Boolean = false,
    relinkTypedOriginal: (suspend (ProLayer, Uri, () -> Boolean) -> NativeWorkFailure?)? = null,
    openStandaloneNamedProject: (suspend (
        NamedProject<ProStore.SavedProject>, ProStandaloneOpenSource, () -> Boolean
    ) -> NativeWorkFailure?)? = null
) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val exportPixelBudget = remember(context) {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        GeometryMath.safeExportPixels(manager.memoryClass)
    }
    val intendedExportSize = ProMath.intendedCanvasSize(document)
    val safeExportSize = intendedExportSize.within(ProMath.MAX_EXPORT_EDGE, exportPixelBudget)
    val scope = rememberCoroutineScope()
    val restoredContext = remember {
        session.settledContext?.let { saved ->
            if (session.settledContextDocument === document) {
                saved.normalizedFor(document, session.saveTarget.workId,
                    session.contentRevision, session.sourceRevision)
            } else {
                NativeProViewContext.neutral(session.saveTarget.workId,
                    session.contentRevision, session.sourceRevision).copy(selectionUnavailable = true)
            }
        }
    }
    var selected by remember {
        mutableIntStateOf(when (val target = restoredContext?.target) {
            is NativeProViewTarget.Leaf -> document.indexOfLayerId(target.id).coerceAtLeast(0)
            NativeProViewTarget.None -> -1
            else -> session.selectedLayer.coerceIn(0, document.layers.lastIndex.coerceAtLeast(0))
        })
    }
    var section by remember {
        mutableStateOf(when (restoredContext?.tool) {
            NativeProContextTool.LAYERS -> ProSection.LAYERS
            NativeProContextTool.MASK -> ProSection.MASK
            NativeProContextTool.PIXEL -> ProSection.PIXEL
            null -> if (session.section == ProSection.BLEND) ProSection.LAYERS else session.section
        })
    }
    var showLayerProperties by remember {
        mutableStateOf(restoredContext == null && (session.section == ProSection.BLEND || session.layerPropertiesOpen))
    }
    val toolStripState = rememberLazyListState()
    var transform by remember { mutableStateOf(if (restoredContext == null) session.transform else ProTransform.SIZE) }
    var chrome by remember { mutableStateOf(session.chromeVisible) }
    var expanded by remember { mutableStateOf(session.panelExpanded) }
    var finishedOutput by remember { mutableStateOf(restoredContext == null && document.linkedFinishes.isNotEmpty()) }
    var showFile by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<Pair<ProLayerEditOwner, String>?>(null) }
    var grouping by remember { mutableStateOf<ProHierarchySelection?>(null) }
    var showArrangement by remember { mutableStateOf(false) }
    var arrangementRequest by remember { mutableStateOf<ProArrangementRequest?>(null) }
    var activeGroupId by remember { mutableStateOf((restoredContext?.target as? NativeProViewTarget.Group)?.id) }
    var renameGroup by remember { mutableStateOf<Pair<ProGroupEdit, String>?>(null) }
    var groupOffset by remember { mutableStateOf<ProGroupEdit?>(null) }
    var groupOpacityEdit by remember { mutableStateOf<Pair<ProGroupEdit, Float>?>(null) }
    var groupDensityEdit by remember { mutableStateOf<Pair<ProGroupEdit, Int>?>(null) }
    var groupMaskStroke by remember { mutableStateOf<ProGroupMaskStroke?>(null) }
    val groupMaskCopy = remember { ProGroupMaskCopyState() }
    var groupMaskPainting by remember { mutableStateOf(false) }
    var groupMaskBrush by remember { mutableStateOf(ProEditableMaskBrush()) }
    var subjectFrame by remember { mutableStateOf<ProSubjectFrame?>(null) }
    var subjectDefringe by remember { mutableStateOf<ProSubjectDefringeEdit?>(null) }
    var subjectOpacityEdit by remember { mutableStateOf<ProSubjectOpacityEdit?>(null) }
    var subjectOutline by remember { mutableStateOf<ProSubjectOutlineRequest?>(null) }
    var subjectOutlineResult by remember {
        mutableStateOf<Pair<ProSubjectOutlineRequest, ProSubjectOutlineResult>?>(null)
    }
    var subjectGuidance by remember { mutableStateOf<ProSubjectGuidance?>(null) }
    var subjectStroke by remember { mutableStateOf<ProSubjectGuideStroke?>(null) }
    var subjectResult by remember { mutableStateOf<ProSubjectMatte?>(null) }
    var subjectHint by remember { mutableStateOf(ProSubjectHintKind.KEEP) }
    val liquifyState = rememberProLiquifyInteraction()
    var subjectView by remember { mutableStateOf(ProSubjectPreview.BEFORE) }
    var subjectMessage by remember { mutableStateOf<String?>(null) }
    var subjectTask by remember { mutableStateOf<Any?>(null) }
    var subjectJob by remember { mutableStateOf<Job?>(null) }
    var subjectDisplayed by remember { mutableStateOf<ProLayer?>(null, referentialEqualityPolicy()) }
    var canvasSizeEdit by remember { mutableStateOf<ProCanvasSizeEdit?>(null) }
    var cubicEditing by remember { mutableStateOf<ProCubicEditing?>(null) }
    var cubicGesture by remember { mutableStateOf<ProCubicGesture?>(null) }
    var cubicBooleanDraft by remember { mutableStateOf<ProCubicBooleanDraft?>(null) }
    var showOrderedEffects by remember { mutableStateOf(false) }
    var orderedEffectsEpoch by remember { mutableLongStateOf(0L) }
    var selectedOrderedEffect by remember { mutableStateOf<String?>(null) }
    var insetBevelOpening by remember { mutableStateOf<ProSpatialEffectOpening?>(null) }
    var insetBevelDraft by remember { mutableStateOf<ProInsetBevelDraft?>(null) }
    var insetBevelApply by remember { mutableStateOf<ProInsetBevelApply?>(null) }
    var insetBevelError by remember { mutableStateOf<String?>(null) }
    var groupFilterEditor by remember { mutableStateOf<ProGroupFilterEditor?>(null) }
    val effectMaskInteraction = rememberProEffectMaskInteraction()
    var effectMaskEditor by effectMaskInteraction.editor
    var effectMaskRequest by effectMaskInteraction.request
    var effectMaskRangeCopy by effectMaskInteraction.rangeCopy
    var effectMaskBaseEdit by effectMaskInteraction.baseEdit
    var effectMaskStroke by effectMaskInteraction.stroke
    var effectMaskBrush by effectMaskInteraction.brush
    var pendingEffectSlider by remember {
        mutableStateOf<Pair<ProOrderedEffectTarget, ProOrderedEffectSetting>?>(null)
    }
    var resetGeneration by remember { mutableIntStateOf(0) }
    val restoredViewportPending = remember { AtomicBoolean(restoredContext != null) }
    var viewport by remember(document.canvasAspectRatio, resetGeneration) {
        mutableStateOf(
            if (restoredViewportPending.getAndSet(false)) {
                restoredContext?.viewport?.let { ProViewport(it.zoom, it.x, it.y) } ?: ProViewport()
            } else if (restoredContext == null && resetGeneration == 0 &&
                document.canvasAspectRatio == session.viewportAspect) session.viewport
            else ProViewport()
        )
    }
    var history by remember { mutableStateOf(session.history) }
    var documentEstablished by remember { mutableStateOf(session.documentEstablished) }
    // An untouched landing screen can acquire its first source.
    var resetDocument by remember {
        mutableStateOf(session.resetDocument ?: document.takeIf { it.layers.isNotEmpty() })
    }
    var saveTarget by remember { mutableStateOf(session.saveTarget) }
    var nextWorkId by remember { mutableLongStateOf(session.nextWorkId) }
    var entryDocument by remember { mutableStateOf(session.entryDocument ?: document) }
    var baselines by remember {
        mutableStateOf(session.baselines.ifEmpty {
            mapOf(session.saveTarget.workId to ProWorkBaseline(session.entryDocument ?: document))
        })
    }
    val ownerId = remember { session.ownerId }
    var contentRevision by remember { mutableLongStateOf(session.contentRevision) }
    var sourceRevision by remember { mutableLongStateOf(session.sourceRevision) }
    var retainedSettledContext by remember {
        mutableStateOf(restoredContext?.let {
            if (it.selectionUnavailable) it.copy(selectionUnavailable = false) else it
        })
    }
    var retainedContextDocument by remember { mutableStateOf(document, referentialEqualityPolicy()) }
    var pendingDeparture by remember { mutableStateOf<ProDepartureRequest?>(null) }
    var departureStage by remember { mutableStateOf(ProDepartureStage.PROMPT) }
    var retrySave by remember { mutableStateOf<ProSaveRequest?>(null) }
    var layerEditDraft by remember { mutableStateOf<ProLayerEditDraft?>(null) }
    val selectionInteraction = rememberProSelectionInteraction(session)
    var maskTarget by selectionInteraction.maskTarget
    var maskView by selectionInteraction.maskView
    var maskBrush by selectionInteraction.maskBrush
    var maskPreparation by selectionInteraction.maskPreparation
    var maskStroke by selectionInteraction.maskStroke
    var colorRangeRefinementReview by selectionInteraction.colorRangeRefinementReview
    var colorRangeRefinementApply by selectionInteraction.colorRangeRefinementApply
    var maskCorrectionReview by selectionInteraction.maskCorrectionReview
    var maskCorrectionApply by selectionInteraction.maskCorrectionApply
    var layerEditFrame by remember { mutableStateOf<ProLayerEditFrame?>(null) }
    var preciseTarget by remember { mutableStateOf<ProLayerEditOwner?>(null) }
    var advancedTransformOwner by remember { mutableStateOf<ProLayerEditOwner?>(null) }
    var dragStart by remember { mutableStateOf<ProHistoryEntry?>(null) }
    var activeStroke by remember { mutableStateOf<ProBrushDraft?>(null) }
    var nextBrushId by remember { mutableLongStateOf(0L) }
    var brushFrame by remember { mutableStateOf<ProBrushFrame?>(null) }
    var brushColor by remember { mutableIntStateOf(session.brushColor) }
    var brushSize by remember { mutableFloatStateOf(session.brushSize) }
    var brushOpacity by remember { mutableFloatStateOf(session.brushOpacity) }
    var brushDynamicsEnabled by remember { mutableStateOf(session.brushDynamicsEnabled) }
    var brushSettings by remember { mutableStateOf(session.brushSettings) }
    var brushStylusTilt by remember { mutableStateOf(session.brushStylusTilt) }
    var moveGuideSnap by remember { mutableStateOf(session.moveGuideSnap) }
    var artboardRulers by remember { mutableStateOf(session.artboardRulers) }
    var eraserMode by remember { mutableStateOf(session.eraserMode) }
    var selectionKind by selectionInteraction.selectionKind
    var selectionStart by selectionInteraction.selectionStart
    var draftSelection by selectionInteraction.draftSelection
    var compoundSelection by selectionInteraction.compoundSelection
    var polygonSelection by selectionInteraction.polygonSelection
    var selectionCombine by selectionInteraction.selectionCombine
    var showSavedSelections by selectionInteraction.showSavedSelections
    var showSavedColorRanges by selectionInteraction.showSavedColorRanges
    var colorRangeNameEdit by selectionInteraction.colorRangeNameEdit
    var colorRangeRecall by selectionInteraction.colorRangeRecall
    var colorRangeOwner by selectionInteraction.colorRangeOwner
    var colorRangeFrame by selectionInteraction.colorRangeFrame
    var colorRangePreview by selectionInteraction.colorRangePreview
    var colorRangeApplying by selectionInteraction.colorRangeApplying
    var colorRangePicks by selectionInteraction.colorRangePicks
    var colorRangeSettings by selectionInteraction.colorRangeSettings
    var colorRangeOperation by selectionInteraction.colorRangeOperation
    var colorRangeOverlay by selectionInteraction.colorRangeOverlay
    var colorRangeMessage by selectionInteraction.colorRangeMessage
    var showRefinement by selectionInteraction.showRefinement
    var refinementEpoch by selectionInteraction.refinementEpoch
    var refinementSpec by selectionInteraction.refinementSpec
    var refinementPreview by selectionInteraction.refinementPreview
    var channelEdit by selectionInteraction.channelEdit
    var selectionBeforeDrag by selectionInteraction.selectionBeforeDrag
    var retouchSource by remember { mutableStateOf<BrushPoint?>(null) }
    var retouchSourceImage by remember { mutableStateOf<BrushPoint?>(null) }
    val localTone = remember { ProLocalToneWorkflow() }
    var authoredRepairKind by remember { mutableStateOf<ProAuthoredRepairKind?>(null) }
    var cloneDonor by remember { mutableStateOf<ProCloneDonor?>(null) }
    var cloneDonorMode by remember { mutableStateOf(ProCloneDonorMode.FIXED) }
    var cloneSampling by remember { mutableStateOf(ProCloneSampling.ORIGINAL) }
    var cloneAlignment by remember { mutableStateOf<ProCloneAlignment?>(null) }
    var cloneDonorReview by remember { mutableStateOf<ProCloneDonorReview?>(null, referentialEqualityPolicy()) }
    var cloneDonorReviewWork by remember { mutableStateOf<ProCloneDonorReviewWork?>(null) }
    var fillReview by remember { mutableStateOf<ProFillReview?>(null, referentialEqualityPolicy()) }
    var fillApplication by remember { mutableStateOf<ProFillApplication?>(null) }
    var cloneDonorRequest by remember { mutableStateOf<ProCloneDonorRequest?>(null) }
    var cloneBrush by remember { mutableStateOf(ProCloneBrush()) }
    var cloneGesture by remember { mutableStateOf<ProContinuousCloneGesture?>(null) }
    var cloneCapture by remember { mutableStateOf<ProContinuousCloneCapture?>(null) }
    var retouchKind by remember { mutableStateOf(session.retouchKind) }
    var retouchRadius by remember { mutableFloatStateOf(session.retouchRadius) }
    var retouchStrength by remember { mutableFloatStateOf(session.retouchStrength) }
    val latestDocument by remember { mutableStateOf(document, referentialEqualityPolicy()) }
        .also { it.value = document }
    val latestSession by rememberUpdatedState(session)
    var showAdd by remember { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }
    val showingFinishedOutput = finishedOutput && document.linkedFinishes.isNotEmpty()
    // Keep each mode's raster and pending render separate from the other mode's canvas.
    var preview by remember(showingFinishedOutput) { mutableStateOf<Bitmap?>(null) }
    var rendering by remember(showingFinishedOutput) { mutableStateOf(false) }
    val projectDialogs = remember {
        val initialNotice = if (restoredContext?.selectionUnavailable == true &&
            session.initialNotice?.contains(PRO_VIEW_FALLBACK_NOTICE) != true) {
            listOfNotNull(session.initialNotice, PRO_VIEW_FALLBACK_NOTICE).joinToString(" ")
        } else session.initialNotice
        ProProjectDialogState(initialNotice)
    }
    var busy by projectDialogs.busy
    var savingProject by remember { mutableStateOf(false) }
    var exporting by projectDialogs.exporting
    var notice by projectDialogs.notice
    var showExport by projectDialogs.showExport
    var exportSettings by projectDialogs.exportSettings
    val exportJournal = remember(context) { PendingExportJournal(context.filesDir) }
    val layeredTransfer = remember(context) { ProOraExportTransfer(context) }
    var layeredExportReview by projectDialogs.layeredExportReview
    var packageReviewOwner by projectDialogs.packageReviewOwner
    var layeredReviewFailure by projectDialogs.layeredReviewFailure
    var layeredImportReview by projectDialogs.layeredImportReview
    var linkedOriginalsRequest by projectDialogs.linkedOriginalsRequest
    val actionLibrary = remember(context) { ProActionLibrary(context.filesDir) }
    var effectActionState by remember { mutableStateOf<ProEffectActionState?>(null) }
    var exportJournalReady by projectDialogs.exportJournalReady
    var pendingExport by projectDialogs.pendingExport
    var exportLaunchId by projectDialogs.exportLaunchId
    var showExportRecovery by projectDialogs::showExportRecovery
    var exportFailure by projectDialogs.exportFailure
    var exportRecoveryUnavailable by projectDialogs.exportRecoveryUnavailable
    var showSave by projectDialogs.showSave
    var showProjects by projectDialogs.showProjects
    var pendingSavedDelete by projectDialogs.pendingSavedDelete
    var confirmDelete by projectDialogs.confirmDelete
    var deleteError by projectDialogs.deleteError
    var draftName by projectDialogs.draftName
    var pendingReplace by projectDialogs.pendingReplace
    var saveError by projectDialogs.saveError
    var openError by projectDialogs.openError
    var savedNames by projectDialogs.savedNames
    var addPickerOwner by rememberProAddPhotoRequest()
    var subjectBackgroundLayerId by remember { mutableStateOf<String?>(null) }
    var subjectBackgroundRequest by remember { mutableStateOf<ProSubjectBackgroundRequest?>(null) }

    val activeGroup = activeGroupId?.let { document.layerTree?.node(it) as? ProLayerNode.Group }
    var groupMaskView by remember(ownerId, saveTarget.workId, section, chrome, expanded,
        activeGroup?.id, activeGroup?.mask?.id, activeGroup?.mask?.enabled) {
        mutableStateOf(ProEditableMaskView.COMPOSITE)
    }
    val active = document.layers.getOrNull(selected).takeIf { activeGroupId == null }
    val composedCubicEditing = cubicEditing?.takeIf { editing ->
        section == ProSection.STYLE && active?.let { layer ->
            layer.visible && layer.opacity > 0f && layer.cubicPath?.let { editing.node(it) != null } == true
        } == true
    }
    val cubicGestureOwner = if (composedCubicEditing == null) null else remember(
        ownerId, saveTarget.workId, contentRevision, composedCubicEditing
    ) { Any() }
    fun canEditLayer(index: Int): Boolean {
        val layer = latestDocument.layers.getOrNull(index) ?: return false
        return latestDocument.layerTree?.let { tree -> layer.layerId?.let(tree::canEdit) == true } ?: true
    }
    val composedSection = section
    val composedMaskTarget = maskTarget
    val composedOrderedEffectsEpoch = orderedEffectsEpoch
    val composedGroupMaskPainting = groupMaskPainting
    val maskGestureOwner = if (section == ProSection.MASK) remember(
        maskTarget, selected, active?.layerId, active?.paintedMask?.id, activeGroup?.id,
        activeGroup?.mask?.id, groupMaskPainting, groupMaskBrush.penPressure.takeIf { activeGroup != null },
        contentRevision, ownerId, saveTarget.workId
    ) { Any() } else null
    val polygonGestureOwner = polygonSelection?.owner?.takeIf { chrome && expanded }
    val composedSelection = compoundSelection
    val drawsOnCombinedCoverage = composedSelection?.hasCoverageCombinations == true
    val canvasSelectionCombine =
        if (drawsOnCombinedCoverage) selectionCombine.forCombinedCoverage() else selectionCombine
    val selectionGestureOwner = if (section == ProSection.SELECT) remember(
        ownerId, saveTarget.workId, contentRevision, selected, selectionKind, canvasSelectionCombine,
        composedSelection, polygonGestureOwner, showSavedColorRanges
    ) { Any() } else null
    val composedTransform = transform
    val composedContentRevision = contentRevision
    val composedLayerProperties = showLayerProperties
    val composedAdd = showAdd
    val composedSavedSelections = showSavedSelections
    val composedSavedColorRanges = showSavedColorRanges
    val sliderControl = remember(
        document, contentRevision, selected, section, transform, showLayerProperties, showAdd,
        showSavedColorRanges, saveTarget.workId
    ) { Any() }
    val latestSliderControl by rememberUpdatedState(sliderControl)

    fun cancelSubjectTask() {
        subjectTask = null
        subjectJob?.cancel()
        subjectJob = null
    }

    fun clearSubjectDraft() {
        cancelSubjectTask()
        subjectDefringe = null
        subjectOpacityEdit = null
        subjectFrame = null
        subjectGuidance = null
        subjectStroke = null
        subjectResult = null
        subjectHint = ProSubjectHintKind.KEEP
        subjectView = ProSubjectPreview.BEFORE
        subjectMessage = null
        subjectDisplayed = null
    }

    fun hasUnappliedSubjectGuides(): Boolean {
        val draft = subjectGuidance ?: return false
        return draft.hints.isNotEmpty() && draft != active?.paintedMask?.subject?.guidance
    }

    fun closeRetexture() {
        val owner = liquifyState.retextureEdit?.owner
        if (owner != null && layerEditDraft?.owner === owner) layerEditDraft = null
        liquifyState.retextureEdit = null
        liquifyState.retextureGesture = null
        liquifyState.retextureApplying = null
        liquifyState.retextureMessage = null
    }

    fun closeLiquifyStrengthEdit() {
        val edit = liquifyState.liquifyStrengthEdit ?: return
        if ((liquifyState.liquifyApplying as? ProLiquifyApplication.Strength)?.edit === edit) liquifyState.liquifyApplying = null
        if (layerEditDraft === edit.draft) layerEditDraft = null
        liquifyState.liquifyStrengthEdit = null
        liquifyState.liquifyMessage = null
    }

    fun closeLiquifyStrokeReview() {
        val review = liquifyState.liquifyStrokeReview ?: return
        closeLiquifyStrengthEdit()
        if ((liquifyState.liquifyApplying as? ProLiquifyApplication.Remove)?.review === review) liquifyState.liquifyApplying = null
        liquifyState.liquifyStrokeReview = null
        liquifyState.liquifyMessage = null
    }

    fun closeLiquify() {
        closeRetexture()
        closeLiquifyStrokeReview()
        liquifyState.showLiquify = false
        liquifyState.liquifyOpening = null
        liquifyState.liquifyBinding = null
        liquifyState.liquifyStroke = null
        liquifyState.liquifyArea = null
        liquifyState.liquifyAreaCapture = null
        liquifyState.liquifyApplying = null
        liquifyState.liquifyProtectionPreview = null
        liquifyState.liquifyMessage = null
    }

    fun closeInsetBevel() {
        val owner = insetBevelDraft?.owner
        if (owner != null && layerEditDraft?.owner === owner) layerEditDraft = null
        insetBevelOpening = null
        insetBevelDraft = null
        insetBevelApply = null
        insetBevelError = null
    }

    fun closeColorRangeRefinement() {
        val review = colorRangeRefinementReview ?: return
        colorRangeRefinementApply = null
        if (layerEditDraft === review.draft) layerEditDraft = null
        colorRangeRefinementReview = null
        val photo = review.target as? ProColorRangeRefinementTarget.Photo
        if (photo != null && section == ProSection.MASK && maskTarget == ProEditableMaskTarget.MASK &&
            maskView == ProEditableMaskView.COMPOSITE) maskView = photo.previousView
    }

    fun closeMaskCorrectionReview() {
        val review = maskCorrectionReview ?: return
        maskCorrectionApply = null
        if (layerEditDraft === review.draft) layerEditDraft = null
        maskCorrectionReview = null
        if (section == ProSection.MASK && maskTarget == ProEditableMaskTarget.MASK) {
            maskView = review.previousView
        }
    }

    fun closeEffectMask() {
        groupFilterEditor = null
        if (colorRangeRefinementReview?.target is ProColorRangeRefinementTarget.Filter) closeColorRangeRefinement()
        effectMaskEditor = null
        effectMaskRequest = null
        effectMaskRangeCopy = null
        effectMaskBaseEdit = null
        effectMaskStroke = null
    }

    fun closeSavedColorRanges() {
        colorRangeNameEdit = null
        colorRangeRecall = null
        showSavedColorRanges = false
        colorRangeMessage = null
    }

    fun closeColorRange() {
        closeSavedColorRanges()
        colorRangeOwner = null
        colorRangeFrame = null
        colorRangePreview = null
        colorRangeApplying = null
        colorRangePicks = emptyList()
        colorRangeSettings = ProColorRangeSettings()
        colorRangeOperation = ProColorRangeOperation.ADD
        colorRangeOverlay = true
        colorRangeMessage = null
    }

    fun closeRefinement() {
        showRefinement = false
        refinementEpoch++
        refinementPreview = null
    }

    fun closeCloneDonorReview() {
        val review = cloneDonorReview ?: return
        cloneDonorReviewWork = null
        if (layerEditDraft === review.raw || layerEditDraft === review.replacement) layerEditDraft = null
        cloneDonorReview = null
    }

    fun clearFillSelection() {
        val review = fillReview ?: return
        fillApplication = null
        if (layerEditDraft === review.draft) layerEditDraft = null
        fillReview = ProFillReview(review.owner, review.original, kind = review.kind)
    }

    fun closeFillReview() {
        clearFillSelection()
        fillReview = null
    }

    fun clearCloneTool() {
        closeCloneDonorReview()
        closeFillReview()
        cloneGesture = null
        cloneCapture = null
        cloneDonorRequest = null
        cloneDonor = null
        cloneAlignment = null
        cloneDonorMode = ProCloneDonorMode.FIXED
        cloneSampling = ProCloneSampling.ORIGINAL
        authoredRepairKind = null
    }

    fun closeAdvancedTransform() {
        val owner = advancedTransformOwner ?: return
        advancedTransformOwner = null
        if (layerEditDraft?.owner === owner) layerEditDraft = null
    }

    fun clearToolDrafts() {
        closeMaskCorrectionReview()
        closeColorRangeRefinement()
        localTone.close()
        clearCloneTool()
        closeAdvancedTransform()
        cubicEditing = null
        cubicGesture = null
        cubicBooleanDraft = null
        closeColorRange()
        closeRefinement()
        canvasSizeEdit = null
        closeLiquify()
        clearSubjectDraft()
        subjectBackgroundLayerId = null
        subjectBackgroundRequest = null
        showOrderedEffects = false
        closeInsetBevel()
        closeEffectMask()
        orderedEffectsEpoch++
        selectedOrderedEffect = null
        pendingEffectSlider = null
        showArrangement = false
        arrangementRequest = null
        grouping = null
        activeGroupId = null
        renameGroup = null
        groupOffset = null
        groupOpacityEdit = null
        groupDensityEdit = null
        groupMaskStroke = null
        groupMaskCopy.clear()
        groupMaskPainting = false
        layerEditDraft = null
        maskStroke = null
        maskPreparation = null
        maskTarget = ProEditableMaskTarget.CONTENT
        maskView = ProEditableMaskView.COMPOSITE
        preciseTarget = null
        dragStart = null
        selectionBeforeDrag = null
        selectionStart = null
        draftSelection = null
        compoundSelection = null
        polygonSelection = null
        selectionCombine = ProSelectionCombine.REPLACE
        showSavedSelections = false
        channelEdit = null
        retouchSource = null
        retouchSourceImage = null
        activeStroke = null
        brushFrame = null
    }
    fun selectLayer(index: Int) {
        if (index != selected || activeGroupId != null) clearToolDrafts()
        selected = index
    }
    fun selectTool(tool: ProSection) {
        if (busy || exporting || pendingDeparture != null || cloneCapture != null ||
            colorRangeApplying != null || liquifyState.liquifyApplying != null || arrangementRequest != null ||
            subjectBackgroundRequest != null) return
        if (tool != section) {
            if (section == ProSection.SUBJECT && hasUnappliedSubjectGuides()) {
                notice = "Apply the cutout or clear its guides before switching tools."
                return
            }
            closeLiquify()
            closeMaskCorrectionReview()
            closeColorRangeRefinement()
            clearSubjectDraft()
            subjectBackgroundLayerId = null
            closeRefinement()
            closeColorRange()
            clearCloneTool()
            closeAdvancedTransform()
            cubicEditing = null
            cubicGesture = null
            cubicBooleanDraft = null
            canvasSizeEdit = null
            showOrderedEffects = false
            closeEffectMask()
            orderedEffectsEpoch++
            selectedOrderedEffect = null
            pendingEffectSlider = null
            showArrangement = false
            arrangementRequest = null
            grouping = null
            val groupTools = setOf(ProSection.LAYERS, ProSection.MASK, ProSection.PIXEL)
            if (section !in groupTools || tool !in groupTools) activeGroupId = null
            renameGroup = null
            groupOffset = null
            groupOpacityEdit = null
            groupDensityEdit = null
            groupMaskStroke = null
            groupMaskCopy.clear()
            groupMaskPainting = false
            showSavedSelections = false
            polygonSelection = null
            channelEdit = null
            showAdd = false
            showLayerProperties = false
            layerEditDraft = null
            maskStroke = null
            maskPreparation = null
            maskTarget = ProEditableMaskTarget.CONTENT
            maskView = ProEditableMaskView.COMPOSITE
            preciseTarget = null
            dragStart = null
            selectionBeforeDrag = null
            selectionStart = null
            retouchSource = null
            retouchSourceImage = null
            activeStroke = null
            brushFrame = null
        }
        section = tool
        if (tool != ProSection.LAYERS && tool != ProSection.CANVAS) finishedOutput = false
        expanded = true
    }
    fun publishDocument(next: ProDocument) {
        if (next != latestDocument) {
            if (next != ProDocument()) documentEstablished = true
            contentRevision++
            if (next.layers.map { it.uri } != latestDocument.layers.map { it.uri }) sourceRevision++
        }
        val retainedWork = (history.undo + history.redo).map { it.saveTarget.workId }.toSet() + saveTarget.workId
        baselines = baselines.filterKeys { it in retainedWork }
        onDocument(next)
    }
    // An unselected view stays local; native history retains its legacy bounded ordinal.
    fun historyEntry(current: ProDocument = document) =
        ProHistoryEntry(current, resetDocument,
            selected.coerceIn(0, current.layers.lastIndex.coerceAtLeast(0)), saveTarget)

    fun canEditDocument() = !busy && !exporting && pendingDeparture == null && subjectBackgroundRequest == null &&
        layeredExportReview == null && layeredImportReview == null && effectActionState == null && subjectOutline == null &&
        cloneCapture == null && colorRangeApplying == null && liquifyState.liquifyApplying == null && arrangementRequest == null

    fun canChangeFixedEffectMaskGeometry(layer: ProLayer, canvasAspect: Float): Boolean {
        if (layer.fixedEffectMaskBasesFit(canvasAspect)) return true
        notice = if (layer.hasLinkedEffectMaskBase) {
            "Use Reset and link to photo in the filter mask before changing this geometry."
        } else FIXED_EFFECT_MASK_GEOMETRY_NOTICE
        return false
    }

    fun commit(
        next: ProDocument,
        nextReset: ProDocument? = resetDocument,
        nextTarget: ProSaveTarget = saveTarget,
        allowBusy: Boolean = false,
        nextSelection: Int = selected
    ): Boolean {
        if (!allowBusy && !canEditDocument()) return false
        if (!next.layers.all { canChangeFixedEffectMaskGeometry(it, next.canvasAspectRatio) }) return false
        if (next.layers.any { it.paintedMask?.subject?.atNativeResolution == false }) return false
        if (!ProLayerPrecision.validPhotoPerspectiveHierarchy(next)) {
            notice = if (next.layers.any {
                    it.hasFrozenPaintedPerspective && !ProLayerPrecision.supportsPerspectivePaintedMask(next, it)
                }) "Link the fixed mask before clipping its photo or moving it into this group."
                else "Reset the photo’s perspective to use this clipping or group mask arrangement."
            return false
        }
        if ((next.layerTree != null || next.savedSelections.channels.isNotEmpty() ||
            next.savedColorRanges.ranges.isNotEmpty() ||
            next.layers.any { it.compoundMask != null || it.paintedMask?.linkedSelection != null ||
                it.paintedMask?.subject != null ||
                it.effectStack != null || it.cubicPath != null || it.authoredClone != null || it.authoredHeal != null ||
                    it.advancedPrecision != null || it.mask?.anchor?.precision != null ||
                    it.paintedMask?.colorRange != null || it.effectMaskSource() != null || it.liquify != null ||
                    it.brushDynamics.isNotEmpty() || it.backdropGradient != null || it.localTone != null ||
                    it.paintedMask?.attachment != null }) &&
            !ProMath.valid(next)) return false
        val nextExportSize = ProMath.intendedCanvasSize(next).within(ProMath.MAX_EXPORT_EDGE, exportPixelBudget)
        if (!ProRaster.supportsProjectedGroupComposition(next, nextExportSize) ||
            !ProRaster.supportsGroupExpandingEffectComposition(next)) {
            notice = "This group composition exceeds the current rendering budget."
            return false
        }
        history = history.checkpoint(historyEntry(latestDocument), ProHistoryEntry(next, nextReset,
            nextSelection.coerceIn(0, next.layers.lastIndex.coerceAtLeast(0)), nextTarget))
        resetDocument = nextReset
        saveTarget = nextTarget
        layerEditDraft = null
        publishDocument(next)
        return true
    }

    fun moveSelectedLayer(offset: Int) {
        val index = selected
        val layer = document.layers.getOrNull(index) ?: return
        if (!canEditLayer(index)) return
        val tree = document.layerTree
        if (tree != null) {
            val id = layer.layerId ?: return
            val moved = tree.move(id, offset) ?: return
            val next = document.withLayerTree(moved)
            if (commit(next)) selectLayer(next.indexOfLayerId(id))
        } else {
            val destination = index + offset
            if (destination !in document.layers.indices) return
            val layers = ProMath.move(document.layers, index, destination)
            if (commit(document.copy(layers = layers))) selectLayer(destination)
        }
    }

    fun duplicateSelectedLayer() {
        val index = selected
        val layer = document.layers.getOrNull(index) ?: return
        if (!canEditLayer(index) || layer.kind == ProLayerKind.TEXT || document.layers.size >= ProMath.MAX_LAYERS) return
        val renamed = layer.copy(name = layer.name.take(32) + " copy", paintedMask = null, compoundMask = null,
            authoredClone = null, authoredHeal = null, liquify = null, localTone = null).withNewLayerId()
        val source = layer.sourceSize
        val copy = if (layer.kind == ProLayerKind.IMAGE && source != null) {
            ProImageGeometry.recordImport(renamed, source, placement = layer.sourcePlacement).rebindEffectMaskPlacement()
        } else {
            val placement = layer.sourcePlacement?.copy(id = java.util.UUID.randomUUID().toString())
            renamed.copy(sourcePlacement = placement)
        }
        val duplicateWithMask = layer.paintedMask?.let { mask ->
            copy.copy(paintedMask = mask.rebound(java.util.UUID.randomUUID().toString(),
                requireNotNull(copy.layerId), requireNotNull(copy.nativePlacementId)))
        } ?: layer.compoundMask?.let { compound ->
            copy.copy(compoundMask = compound.copy(attachment = compound.attachment.copy(
                layerId = requireNotNull(copy.layerId), placementId = copy.nativePlacementId,
                orientedSourceSize = copy.sourceSize
            )))
        } ?: copy
        val clone = layer.authoredClone
        val heal = layer.authoredHeal
        val repairPixels = (clone?.donorPixels ?: 0) + (heal?.donorPixels ?: 0)
        if (ProAuthoredClone.documentDonorPixels(document) + repairPixels > ProAuthoredClone.MAX_DOCUMENT_PATCH_PIXELS) {
            notice = if (heal == null) "This project cannot hold another copy of the selected clone strokes."
                else "This project cannot hold another copy of the selected repair strokes."
            return
        }
        val liquify = layer.liquify
        if (ProLiquifyRecord.pointCount(document) + liquify?.strokes.orEmpty().sumOf { it.points.size } >
            ProLiquifyRecord.MAX_DOCUMENT_POINTS) {
            notice = "This project cannot hold another copy of the selected Liquify strokes."
            return
        }
        if (ProLocalToneRecord.pointCount(document) + (layer.localTone?.pointCount ?: 0) >
            ProLocalToneRecord.MAX_DOCUMENT_POINTS) {
            notice = "This project cannot hold another copy of the selected Dodge & burn strokes."
            return
        }
        val duplicate = duplicateWithMask.copy(authoredClone = clone?.rebound(duplicateWithMask),
            authoredHeal = heal?.rebound(duplicateWithMask), liquify = liquify?.reowned(duplicateWithMask),
            localTone = layer.localTone?.rebound(duplicateWithMask))
        val duplicateId = requireNotNull(duplicate.layerId)
        val tree = document.layerTree
        val next = if (tree != null) {
            val amended = tree.duplicateAfter(requireNotNull(layer.layerId), duplicateId) ?: return
            document.copy(layers = document.layers + duplicate).withLayerTree(amended)
        } else document.copy(layers = document.layers.toMutableList().apply { add(index + 1, duplicate) })
        if ((layer.paintedMask != null || layer.compoundMask != null || layer.effectStack != null || layer.cubicPath != null) &&
            !ProMath.valid(next)) {
            notice = "This project cannot hold another copy of the selected layer."
            return
        }
        if (commit(next)) selectLayer(next.indexOfLayerId(duplicateId))
    }

    fun deleteSelectedLayer() {
        val index = selected
        val layer = document.layers.getOrNull(index) ?: return
        if (!canEditLayer(index)) return
        val remaining = document.layers.filterIndexed { layerIndex, _ -> layerIndex != index }
        if (remaining.isEmpty() && (document.savedSelections.channels.isNotEmpty() ||
                document.savedColorRanges.ranges.isNotEmpty())) {
            notice = "Remove the saved selections and Color ranges before removing the last layer."
            return
        }
        val tree = document.layerTree
        val next = if (tree != null) {
            val reduced = tree.removeLayer(requireNotNull(layer.layerId)) ?: return
            if (remaining.isEmpty() && reduced.roots.isNotEmpty()) {
                notice = "Ungroup the remaining layers before removing the last layer."
                return
            }
            if (reduced.roots.isEmpty()) document.copy(layers = remaining, layerTree = null)
            else document.copy(layers = remaining).withLayerTree(reduced)
        } else document.copy(layers = remaining)
        val result = if (remaining.isEmpty()) next.copy(oraExternalText = null, psdCopyright = null) else next
        if (commit(result)) {
            clearToolDrafts()
            selected = index.coerceAtMost(remaining.lastIndex).coerceAtLeast(0)
        }
    }

    fun toggleLayerVisibility(index: Int) {
        if (!canEditLayer(index)) return
        val layer = document.layers.getOrNull(index) ?: return
        val layers = document.layers.toMutableList().also {
            it[index] = layer.copy(visible = !layer.visible)
        }
        if (commit(document.copy(layers = layers)) && index == selected && layer.visible) {
            clearToolDrafts()
        }
    }

    fun layerEditOwner(layer: ProLayer): ProLayerEditOwner? {
        val current = latestDocument
        if (!canEditDocument() || activeGroupId != null || grouping != null || !canEditLayer(selected) || composedContentRevision != contentRevision ||
            latestSession.contentRevision > contentRevision ||
            current.layers.getOrNull(selected) !== layer) return null
        return ProLayerEditOwner(current, history, selected, layer, saveTarget.workId, contentRevision)
    }

    fun ownsLayerEdit(owner: ProLayerEditOwner): Boolean =
        canEditDocument() && activeGroupId == null && grouping == null && canEditLayer(owner.index) &&
            owner.workId == saveTarget.workId && owner.revision == contentRevision &&
            latestSession.ownerId == ownerId && latestSession.contentRevision <= contentRevision &&
            owner.document === latestDocument && owner.history === history && owner.index == selected &&
            latestDocument.layers.getOrNull(owner.index) === owner.layer

    fun ownsCubicBoolean(draft: ProCubicBooleanDraft): Boolean =
        cubicBooleanDraft === draft && section == ProSection.STYLE && ownsLayerEdit(draft.owner)

    val composedCubicBoolean = cubicBooleanDraft?.takeIf(::ownsCubicBoolean)

    fun withEditedLayer(owner: ProLayerEditOwner, updated: ProLayer): ProDocument =
        owner.document.copy(layers = owner.document.layers.toMutableList().also { it[owner.index] = updated })

    fun currentCloneDonor(layer: ProLayer?): ProCloneDonor? =
        cloneDonor?.takeIf { donor ->
            donor.position.workId == saveTarget.workId && donor.position.sourceRevision == sourceRevision &&
                layer != null && ProAuthoredClone.basisFor(layer) == donor.position.target &&
                (donor.stack?.ownsGraph(latestDocument, layer) != false)
        }

    fun currentCloneAlignment(donor: ProCloneDonor?): ProCloneAlignment? =
        cloneAlignment?.takeIf {
            donor === it.donor && it.document === latestDocument &&
                it.history === history && it.revision == contentRevision
        }

    fun setCloneDonor(layer: ProLayer?, point: BrushPoint, width: Int, height: Int): Boolean {
        val kind = authoredRepairKind ?: return false
        if (section != ProSection.RETOUCH || !kind.needsDonor || layer == null || cloneDonorReview != null ||
            fillReview != null ||
            !layer.visible || layer.opacity <= 0f) return false
        val owner = layerEditOwner(layer) ?: return false
        val target = ProAuthoredClone.basisFor(layer) ?: return false
        val sampling = if (kind.samplesStack) cloneSampling else ProCloneSampling.ORIGINAL
        val stack = ProCloneStackSample.prepare(owner.document, layer, sampling, healing = kind == ProAuthoredRepairKind.HEAL)
        if (sampling != ProCloneSampling.ORIGINAL && stack == null) {
            notice = "This photo stack cannot be sampled at its native pixels. Choose Original photo."
            return true
        }
        val image = ProMath.canvasToImageNormalized(layer, width, height, point)
        if (image == null) {
            notice = "Tap inside the selected photo to set the donor."
        } else {
            cloneDonor = null
            cloneAlignment = null
            cloneDonorRequest = ProCloneDonorRequest(owner, ProCloneDonorPosition(
                saveTarget.workId, sourceRevision, target, ProMaskPoint(image.x, image.y), point), stack)
            notice = ""
        }
        return true
    }

    LaunchedEffect(cloneDonorRequest) {
        val request = cloneDonorRequest ?: return@LaunchedEffect
        val layer = request.owner.layer
        try {
            val donor = withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                val stack = request.stack?.verify(context) { job.ensureActive() }
                val source = if (stack != null) stack.targetSource else {
                    ProMaskSource.verify(context, layer, layer.boundPhotoSource()) { job.ensureActive() }
                }
                ProCloneDonor(request.position, source, stack)
            }
            if (cloneDonorRequest === request && request.position.sourceRevision == sourceRevision &&
                donor.source.size == request.position.target.size && ownsLayerEdit(request.owner)) {
                cloneDonor = donor
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (cloneDonorRequest === request) notice = if (request.stack != null) {
                "Could not verify the sampled photo stack. Tap to set the donor again."
            } else "Could not verify the selected photo. Tap to set the donor again."
        } finally {
            if (cloneDonorRequest === request) cloneDonorRequest = null
        }
    }

    fun beginClone(layer: ProLayer?, point: BrushPoint, width: Int, height: Int) {
        val kind = authoredRepairKind ?: return
        if (section != ProSection.RETOUCH || layer == null || cloneDonorReview != null || fillReview != null ||
            !layer.visible || layer.opacity <= 0f) return
        val owner = layerEditOwner(layer) ?: return
        val target = ProAuthoredClone.basisFor(layer) ?: return
        val donor = if (kind.needsDonor) currentCloneDonor(layer) else null
        if (kind.needsDonor && donor == null) {
            notice = if (cloneDonorRequest != null) "Checking the original photo."
                else "Tap the original photo to set a donor first."
            return
        }
        val image = ProMath.canvasToImageNormalized(layer, width, height, point) ?: return
        if (kind == ProAuthoredRepairKind.BLEND && !ProSeamlessBlend.supports(layer)) return
        val brush = if (kind.usesSmallPatch) {
            cloneBrush.copy(radius = cloneBrush.radius.coerceAtMost(ProHarmonicFill.maxBrushRadius(target.size)))
        } else cloneBrush
        val start = ProMaskPoint(image.x, image.y)
        val anchor = if (kind == ProAuthoredRepairKind.CLONE && cloneDonorMode == ProCloneDonorMode.ALIGNED) {
            currentCloneAlignment(donor)?.anchor ?: start
        } else null
        cloneGesture = ProContinuousCloneGesture(owner, kind, donor, target, brush, width, height,
            listOf(start), alignedDestination = anchor)
    }

    fun extendClone(point: BrushPoint) {
        val draft = cloneGesture ?: return
        if (draft.exceedsBudget || !ownsLayerEdit(draft.owner)) return
        val image = ProMath.canvasToImageNormalized(draft.owner.layer, draft.canvasWidth, draft.canvasHeight, point)
            ?: return
        val next = ProMaskPoint(image.x, image.y)
        if (next == draft.points.last()) return
        cloneGesture = if (draft.points.size == ProMaskCoverage.MAX_POINTS_PER_STROKE)
            draft.copy(exceedsBudget = true) else draft.copy(points = draft.points + next)
    }

    fun finishClone(cancel: Boolean) {
        val draft = cloneGesture ?: return
        cloneGesture = null
        val owner = draft.owner
        if (cancel || draft.kind != authoredRepairKind || !ownsLayerEdit(owner) ||
            (draft.kind.needsDonor && draft.donor !== currentCloneDonor(owner.layer))) return
        if (draft.exceedsBudget) {
            notice = "This ${draft.kind.stroke} stroke is too long. Try two shorter strokes."
            return
        }
        val brush = draft.brush
        val target = draft.target
        val blend = draft.kind == ProAuthoredRepairKind.BLEND
        val points = if (blend) {
            listOf(ProSeamlessBlend.nativeCenter(draft.points.first(), target.size)) + draft.points.drop(1)
        } else draft.points
        val selection = ProMaskStroke(points, brush.radius, 255, brush.hardness)
        val stroke = draft.donor?.let {
            val donor = if (blend) ProSeamlessBlend.nativeCenter(it.position.point, target.size) else it.position.point
            ProCloneStroke(donor, selection, brush.strength, draft.alignedDestination)
        }
        if (stroke?.alignedDestination != null && !stroke.alignedDonorPathFits()) {
            notice = "The aligned donor would leave the original photo. Use a shorter stroke or choose a new donor."
            return
        }
        if (blend && (stroke == null || stroke.donorRegionFor(target)?.let {
                ProSeamlessBlend.targetRegion(stroke, target, it)
            } == null)) {
            notice = "Choose a different donor and use a small stroke away from the photo edge."
            return
        }
        val id = java.util.UUID.randomUUID().toString()
        val prior = if (draft.kind == ProAuthoredRepairKind.HEAL) owner.layer.authoredHeal else owner.layer.authoredClone
        val old = prior?.recipe ?: ProCloneRecipe()
        if (stroke != null) {
            val donorPixels = stroke.donorRegionFor(target)?.pixelCount ?: 0
            if (donorPixels !in 1..ProAuthoredClone.MAX_PATCH_PIXELS ||
                ProAuthoredClone.documentDonorPixels(owner.document) + donorPixels >
                    ProAuthoredClone.MAX_DOCUMENT_PATCH_PIXELS || !old.canAppend(target, id, stroke)) {
                notice = "This ${draft.kind.stroke} stroke exceeds the capture limit. Try a smaller brush or shorter stroke."
                return
            }
        }
        cloneCapture = ProContinuousCloneCapture(draft, id, selection, stroke)
    }

    fun captureStackClone(
        capture: ProContinuousCloneCapture, stack: ProCloneStackSample.Verified, checkActive: () -> Unit
    ): ProAuthoredClone {
        val owner = capture.gesture.owner
        val target = capture.gesture.target
        val stroke = requireNotNull(capture.stroke)
        val recipe = owner.layer.authoredClone?.recipe ?: ProCloneRecipe()
        val footprint = stroke.donorRegionFor(target)?.pixelCount ?: 0
        if (footprint !in 1..ProAuthoredClone.MAX_PATCH_PIXELS ||
            ProAuthoredClone.documentDonorPixels(owner.document) + footprint > ProAuthoredClone.MAX_DOCUMENT_PATCH_PIXELS ||
            !recipe.canAppend(target, capture.id, stroke)) {
            throw ProCloneStackSample.Declined("This stroke exceeds the project’s clone limit.")
        }
        val bitmap = stack.render(context, checkActive)
        try {
            val patch = requireNotNull(ProCloneDonorPatch.capture(target, owner.revision, stroke, checkActive) { rect, out ->
                stack.read(bitmap, rect, out)
            })
            return ProAuthoredClone(stack.targetSource, ProCloneRecipe(recipe.operations +
                ProCloneOperation(capture.id, stroke, patch, sampling = stack.sampling)))
        } finally {
            bitmap.recycle()
        }
    }

    fun cancelRepairCapture(capture: ProContinuousCloneCapture) {
        if (cloneCapture !== capture) return
        cloneCapture = null
        notice = "Unfinished ${capture.gesture.kind.stroke} stroke canceled."
    }

    LaunchedEffect(cloneCapture) {
        val capture = cloneCapture ?: return@LaunchedEffect
        val draft = capture.gesture
        val owner = draft.owner
        val layer = owner.layer
        val target = draft.target
        val heal = draft.kind == ProAuthoredRepairKind.HEAL
        val harmonic = draft.kind == ProAuthoredRepairKind.FILL
        val seamless = draft.kind == ProAuthoredRepairKind.BLEND
        val prior = if (heal) layer.authoredHeal else layer.authoredClone
        try {
            val readCancellation = ProMaskSource.ReadCancellation()
            val record = readCancellation.run {
                val job = currentCoroutineContext()
                val stack = draft.donor?.stack
                if (stack != null && !heal) {
                    return@run captureStackClone(capture, stack) { job.ensureActive() }
                }
                val donorBitmap = stack?.render(context) { job.ensureActive() }
                try {
                    val opened = ProMaskSource.open(context, layer, target.size.edge,
                        target.size.pixelCount, draft.donor?.source ?: prior?.source ?: layer.boundPhotoSource(),
                        readCancellation) {
                        job.ensureActive()
                    }
                    try {
                        check(opened.source.size == target.size && opened.bitmap.width == target.size.width &&
                            opened.bitmap.height == target.size.height)
                        val read = { region: ProCloneRegion, pixels: IntArray ->
                            opened.bitmap.getPixels(pixels, 0, region.width, region.left, region.top,
                                region.width, region.height)
                        }
                        val previous = prior?.recipe ?: ProCloneRecipe()
                        val stroke = capture.stroke ?: if (harmonic) {
                            ProHarmonicFill.plan(target, capture.selection, draft.brush.strength)
                        } else {
                            ProMatchedPatch.plan(opened.bitmap, target, capture.selection, draft.brush.strength) { job.ensureActive() }
                        }
                        val donorPixels = stroke.donorRegionFor(target)?.pixelCount ?: 0
                        if (donorPixels !in 1..ProAuthoredClone.MAX_PATCH_PIXELS ||
                            ProAuthoredClone.documentDonorPixels(owner.document) + donorPixels >
                                ProAuthoredClone.MAX_DOCUMENT_PATCH_PIXELS ||
                            !previous.canAppend(target, capture.id, stroke)) {
                            if (harmonic) throw ProHarmonicFill.Declined("This fill exceeds the project’s repair limit.")
                            throw ProMatchedPatch.NoMatch()
                        }
                        val patch = requireNotNull(when {
                            seamless -> {
                                check(ProSeamlessBlend.supports(layer))
                                fun sampler(record: ProAuthoredClone?) = record?.let {
                                    check(it.belongsTo(layer) && it.source == opened.source)
                                    requireNotNull(it.recipe.samplerFor(target, target.size) { job.ensureActive() })
                                }
                                val earlierHeal = sampler(layer.authoredHeal)
                                val earlierRepairs = sampler(prior)
                                ProSeamlessBlend.capture(target, owner.revision, stroke, { job.ensureActive() }, read) { region, pixels ->
                                    read(region, pixels)
                                    earlierHeal?.fill(region, pixels, pixels) { job.ensureActive() }
                                    earlierRepairs?.fill(region, pixels, pixels) { job.ensureActive() }
                                }
                            }
                            harmonic -> ProHarmonicFill.capture(target, owner.revision, stroke, { job.ensureActive() }, read)
                            heal && stack != null -> {
                                val verifiedDonor = checkNotNull(donorBitmap)
                                ProSampledHealing.capture(target, owner.revision, stroke, { job.ensureActive() },
                                    readTarget = read) { region, pixels -> stack.read(verifiedDonor, region, pixels) }
                            }
                            heal -> ProSampledHealing.capture(target, owner.revision, stroke, { job.ensureActive() }, read)
                            else -> ProCloneDonorPatch.capture(target, owner.revision, stroke, { job.ensureActive() }, read)
                        })
                        val kind = when {
                            seamless -> ProCloneOperationKind.SEAMLESS_BLEND
                            harmonic -> ProCloneOperationKind.HARMONIC_FILL
                            else -> ProCloneOperationKind.DONOR
                        }
                        ProAuthoredClone(opened.source, ProCloneRecipe(previous.operations +
                            ProCloneOperation(capture.id, stroke, patch, kind, stack?.sampling ?: ProCloneSampling.ORIGINAL)))
                    } finally {
                        opened.bitmap.recycle()
                    }
                } finally {
                    donorBitmap?.recycle()
                }
            }
            if (cloneCapture !== capture) return@LaunchedEffect
            cloneCapture = null
            val updated = if (heal) layer.copy(authoredHeal = record) else layer.copy(authoredClone = record)
            val next = withEditedLayer(owner, updated)
            if (section == ProSection.RETOUCH && authoredRepairKind == draft.kind && ownsLayerEdit(owner) &&
                (!draft.kind.needsDonor || draft.donor === currentCloneDonor(layer)) &&
                (draft.alignedDestination == null || cloneDonorMode == ProCloneDonorMode.ALIGNED) &&
                commit(next)) {
                draft.alignedDestination?.let { anchor ->
                    cloneAlignment = ProCloneAlignment(requireNotNull(draft.donor), anchor, next, history, contentRevision)
                }
                notice = when (draft.kind) {
                    ProAuthoredRepairKind.PATCH -> "Matched patch applied."
                    ProAuthoredRepairKind.FILL -> "Filled from nearby edges."
                    ProAuthoredRepairKind.HEAL -> "Heal stroke applied."
                    ProAuthoredRepairKind.CLONE -> "Clone stroke applied."
                    ProAuthoredRepairKind.BLEND -> "Seamless blend applied."
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (declined: ProCloneStackSample.Declined) {
            if (cloneCapture === capture) notice = declined.message.orEmpty()
        } catch (declined: ProHarmonicFill.Declined) {
            if (cloneCapture === capture) notice = declined.message.orEmpty()
        } catch (declined: ProSeamlessBlend.Declined) {
            if (cloneCapture === capture) notice = declined.message.orEmpty()
        } catch (_: ProMatchedPatch.NoMatch) {
            if (cloneCapture === capture) notice = "No nearby patch fits this area. Try a smaller mark or set a donor with Clone."
        } catch (_: ProSampledHealing.NeedsOpaquePhoto) {
            if (cloneCapture === capture) notice = "Choose opaque donor and target areas to heal."
        } catch (_: ProSampledHealing.FootprintTooLarge) {
            if (cloneCapture === capture) notice = "This heal stroke is too large. Try a smaller brush or shorter stroke."
        } catch (_: Exception) {
            if (cloneCapture === capture) notice = if (draft.donor?.stack != null) {
                "Could not verify the sampled photo stack. This stroke was canceled."
            } else "Could not read the original photo. This stroke was canceled."
        } finally {
            if (cloneCapture === capture) cloneCapture = null
        }
    }

    fun finishLayerEdit(draft: ProLayerEditDraft, cancel: Boolean) {
        if (layerEditDraft?.owner !== draft.owner) return
        layerEditDraft = null
        if (cancel || !ownsLayerEdit(draft.owner) || draft.layer == draft.owner.layer) return
        val frame = layerEditFrame?.takeIf { it.draft === draft }
        if (commit(withEditedLayer(draft.owner, draft.layer)) && frame != null) preview = frame.bitmap
    }

    fun beginObjectEdit(layer: ProLayer): ProObjectDrag? {
        if (layerEditDraft != null || preciseTarget != null) return null
        val owner = layerEditOwner(layer) ?: return null
        layerEditDraft = ProLayerEditDraft(owner, layer)
        return ProObjectDrag(
            update = update@{ value ->
                val draft = layerEditDraft?.takeIf { it.owner === owner } ?: return@update
                if (!ownsLayerEdit(owner)) return@update
                val updated = layer.copy(x = value.x, y = value.y, scale = value.scale,
                    rotationDegrees = value.rotationDegrees)
                if (draft.layer != updated && canChangeFixedEffectMaskGeometry(updated, owner.document.canvasAspectRatio)) {
                    layerEditDraft = draft.copy(layer = updated)
                }
            },
            finish = { cancel ->
                layerEditDraft?.takeIf { it.owner === owner }?.let { finishLayerEdit(it, cancel) }
            }
        )
    }

    fun ownsActiveDeck(): Boolean =
        chrome && expanded && canEditDocument() && composedSection == section &&
            composedTransform == transform && composedLayerProperties == showLayerProperties &&
            composedAdd == showAdd && composedSavedSelections == showSavedSelections &&
            composedSavedColorRanges == showSavedColorRanges && composedContentRevision == contentRevision && sliderControl === latestSliderControl

    fun ownsDocumentDeck(): Boolean = ownsActiveDeck() && latestDocument === document &&
        latestSession.ownerId == ownerId && latestSession.contentRevision <= contentRevision

    fun ownsFillReview(review: ProFillReview): Boolean =
        fillReview === review && section == ProSection.RETOUCH && authoredRepairKind == review.kind &&
            chrome && expanded && ownsLayerEdit(review.owner) &&
            (if (review.kind == ProAuthoredRepairKind.HEAL) review.owner.layer.authoredHeal
                else review.owner.layer.authoredClone) === review.original

    fun openFillReview(layer: ProLayer, kind: ProAuthoredRepairKind = ProAuthoredRepairKind.FILL) {
        if (!ownsDocumentDeck() || authoredRepairKind != kind ||
            kind !in setOf(ProAuthoredRepairKind.FILL, ProAuthoredRepairKind.CLONE,
                ProAuthoredRepairKind.HEAL, ProAuthoredRepairKind.PATCH) ||
            fillReview != null || cloneDonorReview != null || cloneDonorReviewWork != null ||
            cloneDonorRequest != null || cloneGesture != null || cloneCapture != null ||
            layerEditDraft != null || !layer.visible || layer.opacity <= 0f) return
        val owner = layerEditOwner(layer) ?: return
        val original = (if (kind == ProAuthoredRepairKind.HEAL) layer.authoredHeal else layer.authoredClone)
            ?.takeIf { record ->
                record.recipe.operations.any {
                    it.kind == if (kind == ProAuthoredRepairKind.FILL) ProCloneOperationKind.HARMONIC_FILL
                        else ProCloneOperationKind.DONOR
                }
            } ?: return
        fillReview = ProFillReview(owner, original, kind = kind)
    }

    fun selectRepairStrength(review: ProFillReview, operation: ProCloneOperation) {
        if (!ownsDocumentDeck() || !ownsFillReview(review) || fillApplication != null ||
            review.kind == ProAuthoredRepairKind.FILL || operation.kind != ProCloneOperationKind.DONOR ||
            review.original.recipe.operations.none { it === operation }) return
        if (layerEditDraft === review.draft) layerEditDraft = null
        fillReview = review.copy(operation = operation, draft = null, after = true,
            strength = operation.stroke.strength, hardness = null)
    }

    fun selectRepairHardness(review: ProFillReview, operation: ProCloneOperation) {
        if (!ownsDocumentDeck() || !ownsFillReview(review) || fillApplication != null ||
            review.kind == ProAuthoredRepairKind.FILL || operation.kind != ProCloneOperationKind.DONOR ||
            review.original.recipe.operations.none { it === operation }) return
        if (layerEditDraft === review.draft) layerEditDraft = null
        fillReview = review.copy(operation = operation, draft = null, after = true,
            strength = null, hardness = operation.stroke.destination.hardness)
    }

    fun previewFillRemoval(review: ProFillReview, operation: ProCloneOperation) {
        if (!ownsDocumentDeck() || !ownsFillReview(review) || fillApplication != null ||
            review.kind != ProAuthoredRepairKind.FILL || operation.kind != ProCloneOperationKind.HARMONIC_FILL ||
            review.original.recipe.operations.none { it === operation }) return
        val remaining = review.original.recipe.operations.filterNot { it.id == operation.id }
        val record = if (remaining.isEmpty()) null else review.original.copy(recipe = ProCloneRecipe(remaining))
        val updated = review.owner.layer.copy(authoredClone = record)
        val previewDocument = if (record == null && updated.originalIdentity == null) {
            withEditedLayer(review.owner, updated.copy(originalIdentity = review.original.source))
        } else null
        val draft = ProLayerEditDraft(review.owner, updated, previewDocument = previewDocument)
        layerEditDraft = draft
        fillReview = review.copy(operation = operation, draft = draft, after = true)
    }

    fun previewFillStrength(review: ProFillReview, strength: Int) {
        if (!ownsDocumentDeck() || !ownsFillReview(review) || fillApplication != null ||
            review.hardness != null || strength !in 1..255 || review.strength == strength) return
        val operation = review.operation ?: return
        val draft = if (strength == operation.stroke.strength) null else {
            val record = ProRepairStrength.preview(review.original, operation, strength) ?: return
            val updated = if (review.kind == ProAuthoredRepairKind.HEAL) {
                review.owner.layer.copy(authoredHeal = record)
            } else review.owner.layer.copy(authoredClone = record)
            ProLayerEditDraft(review.owner, updated)
        }
        layerEditDraft = draft
        fillReview = review.copy(draft = draft, after = true, strength = strength)
    }

    fun previewRepairHardness(review: ProFillReview, hardness: Float) {
        if (!ownsDocumentDeck() || !ownsFillReview(review) || fillApplication != null ||
            review.kind == ProAuthoredRepairKind.FILL || review.hardness == null ||
            !hardness.isFinite() || hardness !in 0f..1f || review.hardness == hardness) return
        val operation = review.operation ?: return
        val draft = if (hardness == operation.stroke.destination.hardness) null else {
            val record = ProRepairHardness.preview(review.original, operation, hardness) ?: return
            val updated = if (review.kind == ProAuthoredRepairKind.HEAL) {
                review.owner.layer.copy(authoredHeal = record)
            } else review.owner.layer.copy(authoredClone = record)
            ProLayerEditDraft(review.owner, updated)
        }
        layerEditDraft = draft
        fillReview = review.copy(draft = draft, after = true, hardness = hardness)
    }

    fun compareFillPreview(review: ProFillReview, after: Boolean) {
        if (!ownsDocumentDeck() || !ownsFillReview(review) || fillApplication != null || review.draft == null) return
        layerEditDraft = review.draft.takeIf { after }
        fillReview = review.copy(after = after)
    }

    val shownFillReview = fillReview?.takeIf(::ownsFillReview)
    LaunchedEffect(fillReview, shownFillReview) {
        if (fillReview != null && shownFillReview == null) closeFillReview()
    }
    LaunchedEffect(fillApplication) {
        val request = fillApplication ?: return@LaunchedEffect
        val review = request.review
        val draft = review.draft ?: return@LaunchedEffect
        try {
            withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                ProMaskSource.snapshot(context, Uri.parse(review.owner.layer.uri), review.original.source) {
                    job.ensureActive()
                }.use { job.ensureActive() }
            }
            val frame = layerEditFrame
            if (fillApplication === request && ownsFillReview(review) && review.after &&
                layerEditDraft === draft && frame?.draft === draft &&
                commit(withEditedLayer(review.owner, draft.layer))) {
                preview = frame.bitmap
                closeFillReview()
                notice = if (review.hardness != null) "Repair hardness updated."
                    else if (review.kind != ProAuthoredRepairKind.FILL) "Repair strength updated."
                    else if (review.strength == null) "Fill removed." else "Fill strength updated."
            }
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (_: OutOfMemoryError) {
            if (fillApplication === request && ownsFillReview(review)) {
                notice = if (review.kind == ProAuthoredRepairKind.FILL) {
                    "There is not enough memory to verify this photo. The fill was kept."
                } else "There is not enough memory to verify this photo. The repair was kept."
            }
        } catch (_: Exception) {
            if (fillApplication === request && ownsFillReview(review)) {
                notice = if (review.kind == ProAuthoredRepairKind.FILL) {
                    "The original photo could not be verified. The fill was kept."
                } else "The original photo could not be verified. The repair was kept."
            }
        } finally {
            if (fillApplication === request) fillApplication = null
        }
    }

    fun donorReviewRecord(layer: ProLayer, kind: ProAuthoredRepairKind): ProAuthoredClone? = when (kind) {
        ProAuthoredRepairKind.CLONE -> layer.authoredClone
        ProAuthoredRepairKind.HEAL -> layer.authoredHeal
        else -> null
    }

    fun canReviewDonor(
        layer: ProLayer, current: ProDocument, operation: ProCloneOperation, kind: ProAuthoredRepairKind
    ): Boolean {
        if (!operation.canResampleDonor || current.linkedFinishes.isNotEmpty() ||
            !layer.visible || layer.opacity <= 0f) return false
        return if (operation.sampling == ProCloneSampling.ORIGINAL) {
            current.layerTree == null && current.layers.singleOrNull() === layer
        } else ProCloneStackSample.prepare(current, layer, operation.sampling,
            healing = kind == ProAuthoredRepairKind.HEAL) != null
    }

    fun canEditCapturedDonors(layer: ProLayer, current: ProDocument, kind: ProAuthoredRepairKind): Boolean =
        donorReviewRecord(layer, kind)?.recipe?.operations?.any { canReviewDonor(layer, current, it, kind) } == true

    fun ownsCloneDonorReview(review: ProCloneDonorReview): Boolean =
        cloneDonorReview === review && section == ProSection.RETOUCH && chrome && expanded &&
            authoredRepairKind == review.kind && donorReviewRecord(review.owner.layer, review.kind) === review.original &&
            ownsLayerEdit(review.owner)

    fun openCloneDonorReview(layer: ProLayer) {
        val kind = authoredRepairKind ?: return
        if (!ownsDocumentDeck() || !chrome || !expanded ||
            (kind != ProAuthoredRepairKind.CLONE && kind != ProAuthoredRepairKind.HEAL) ||
            cloneDonorReview != null || fillReview != null || cloneCapture != null ||
            cloneGesture != null || cloneDonorRequest != null || layerEditDraft != null ||
            !canEditCapturedDonors(layer, latestDocument, kind)) return
        val exact = layerEditOwner(layer) ?: return
        val original = donorReviewRecord(layer, kind) ?: return
        cloneDonorReview = ProCloneDonorReview(exact, original, kind)
    }

    fun showCloneDonorSample(review: ProCloneDonorReview, operation: ProCloneOperation) {
        if (!ownsDocumentDeck() || !ownsCloneDonorReview(review) || cloneDonorReviewWork != null ||
            !canReviewDonor(review.owner.layer, review.owner.document, operation, review.kind) ||
            review.original.recipe.operations.none { it === operation }) return
        if (operation.sampling != ProCloneSampling.ORIGINAL) {
            val plan = ProCloneStackSample.prepare(review.owner.document, review.owner.layer, operation.sampling,
                healing = review.kind == ProAuthoredRepairKind.HEAL) ?: return
            cloneDonorReviewWork = ProCloneDonorReviewWork.Prepare(review, operation, plan)
            return
        }
        val source = review.owner.layer.copy(edits = EditDocument(), opacity = 1f, blend = ProBlend.NORMAL,
            mask = null, compoundMask = null, paintedMask = null, authoredClone = null, authoredHeal = null,
            retouches = emptyList(), effect = ProPixelEffect.NONE, effectStack = null, localTone = null,
            originalIdentity = review.original.source)
        val raw = ProLayerEditDraft(review.owner, source)
        layerEditDraft = raw
        cloneDonorReview = review.copy(operation = operation, raw = raw, replacement = null,
            after = false, issue = null, stack = null)
    }

    fun captureHealDonor(review: ProCloneDonorReview, donor: ProMaskPoint) {
        val operation = review.operation ?: return
        val raw = review.raw ?: return
        if (review.kind != ProAuthoredRepairKind.HEAL || !ownsDocumentDeck() ||
            !ownsCloneDonorReview(review) || cloneDonorReviewWork != null || review.replacement != null ||
            layerEditDraft !== raw || layerEditFrame?.draft !== raw) return
        val plan = ProHealDonorRevise.prepare(review.original, operation, donor,
            ProAuthoredClone.documentDonorPixels(review.owner.document))
        if (plan == null) {
            cloneDonorReview = review.copy(issue = "Choose a donor with room for the whole heal.")
            return
        }
        cloneDonorReviewWork = ProCloneDonorReviewWork.HealCapture(review, plan)
    }

    fun refreshCloneDonor(review: ProCloneDonorReview) {
        val operation = review.operation ?: return
        val raw = review.raw ?: return
        if (review.kind != ProAuthoredRepairKind.CLONE || operation.sampling == ProCloneSampling.ORIGINAL ||
            review.stack == null || !ownsDocumentDeck() || !ownsCloneDonorReview(review) ||
            cloneDonorReviewWork != null || review.replacement != null ||
            layerEditDraft !== raw || layerEditFrame?.draft !== raw) return
        val plan = ProCloneDonorResample.prepareRefresh(review.original, operation,
            ProAuthoredClone.documentDonorPixels(review.owner.document))
        if (plan == null) {
            cloneDonorReview = review.copy(issue = "The saved donor could not be refreshed. The existing repair was kept.")
            return
        }
        cloneDonorReviewWork = ProCloneDonorReviewWork.Capture(review, plan)
    }

    fun pickReplacementDonor(review: ProCloneDonorReview, point: BrushPoint, width: Int, height: Int) {
        val operation = review.operation ?: return
        val raw = review.raw ?: return
        if (!ownsCloneDonorReview(review) || cloneDonorReviewWork != null || review.replacement != null ||
            layerEditDraft !== raw || layerEditFrame?.draft !== raw) return
        val mapped = ProMath.canvasToImageNormalized(review.owner.layer, width, height, point)
        if (mapped == null) {
            cloneDonorReview = review.copy(issue = if (review.stack == null) "Tap inside the original photo."
                else "Tap inside the target photo on the sampled stack.")
            return
        }
        val donor = ProMaskPoint(mapped.x, mapped.y)
        if (review.kind == ProAuthoredRepairKind.HEAL) {
            if (donor == operation.stroke.donor) {
                cloneDonorReview = review.copy(issue = "Use Refresh saved donor to sample this position again.")
            } else captureHealDonor(review, donor)
            return
        }
        val plan = ProCloneDonorResample.prepare(review.original, operation, donor,
            ProAuthoredClone.documentDonorPixels(review.owner.document))
        if (plan == null) {
            cloneDonorReview = review.copy(issue = "Choose a different donor with room for the whole repair.")
            return
        }
        cloneDonorReviewWork = ProCloneDonorReviewWork.Capture(review, plan)
    }

    fun compareCloneDonor(review: ProCloneDonorReview, after: Boolean) {
        val replacement = review.replacement ?: return
        if (!ownsDocumentDeck() || !ownsCloneDonorReview(review) || cloneDonorReviewWork != null ||
            after == review.after || layerEditDraft !== replacement.takeIf { review.after }) return
        layerEditDraft = replacement.takeIf { after }
        cloneDonorReview = review.copy(after = after, issue = null)
    }

    fun returnFromCloneDonor(review: ProCloneDonorReview) {
        if (cloneDonorReview !== review) return
        closeCloneDonorReview()
        if (review.operation != null && authoredRepairKind == review.kind && ownsLayerEdit(review.owner) &&
            donorReviewRecord(review.owner.layer, review.kind) === review.original) {
            cloneDonorReview = ProCloneDonorReview(review.owner, review.original, review.kind)
        }
    }

    val shownCloneDonorReview = cloneDonorReview?.takeIf(::ownsCloneDonorReview)
    LaunchedEffect(cloneDonorReview, shownCloneDonorReview) {
        val review = cloneDonorReview
        if (review != null && !ownsCloneDonorReview(review)) closeCloneDonorReview()
    }
    LaunchedEffect(cloneDonorReviewWork) {
        val request = cloneDonorReviewWork ?: return@LaunchedEffect
        val review = request.review
        val owner = review.owner
        try {
            when (request) {
                is ProCloneDonorReviewWork.Prepare -> {
                    val stack = withContext(Dispatchers.IO) {
                        val job = currentCoroutineContext()
                        request.plan.verify(context) { job.ensureActive() }
                    }
                    if (cloneDonorReviewWork === request && ownsCloneDonorReview(review)) {
                        val raw = ProLayerEditDraft(owner, owner.layer, previewDocument = stack.document)
                        layerEditDraft = raw
                        cloneDonorReview = review.copy(operation = request.operation, raw = raw,
                            replacement = null, after = false, issue = null, stack = stack)
                    }
                }
                is ProCloneDonorReviewWork.Capture -> {
                    val recipe = withContext(Dispatchers.IO) {
                        val job = currentCoroutineContext()
                        val stack = review.stack
                        if (stack != null) {
                            val bitmap = stack.render(context) { job.ensureActive() }
                            try {
                                request.plan.capture(owner.revision, { job.ensureActive() }) { rect, out ->
                                    stack.read(bitmap, rect, out)
                                }
                            } finally { bitmap.recycle() }
                        } else {
                            val size = review.original.source.size
                            val opened = ProMaskSource.open(context, owner.layer, size.edge, size.pixelCount,
                                review.original.source) { job.ensureActive() }
                            try {
                                check(opened.bitmap.width == size.width && opened.bitmap.height == size.height)
                                request.plan.capture(owner.revision, { job.ensureActive() }) { rect, out ->
                                    opened.bitmap.getPixels(out, 0, rect.width, rect.left, rect.top, rect.width, rect.height)
                                }
                            } finally { opened.bitmap.recycle() }
                        }
                    }
                    if (cloneDonorReviewWork === request && ownsCloneDonorReview(review) &&
                        layerEditDraft === review.raw && layerEditFrame?.draft === review.raw) {
                        if (recipe === review.original) {
                            cloneDonorReview = review.copy(
                                issue = "The saved donor is unchanged. The existing repair was kept.")
                        } else {
                            val revised = ProLayerEditDraft(owner, owner.layer.copy(authoredClone = recipe))
                            layerEditDraft = revised
                            cloneDonorReview = review.copy(replacement = revised, after = true, issue = null)
                        }
                    }
                }
                is ProCloneDonorReviewWork.HealCapture -> {
                    val recipe = withContext(Dispatchers.IO) {
                        val job = currentCoroutineContext()
                        val stack = review.stack
                        if (stack != null) check(stack.targetSource == review.original.source)
                        val donorBitmap = stack?.render(context) { job.ensureActive() }
                        try {
                            val size = review.original.source.size
                            val opened = ProMaskSource.open(context, owner.layer, size.edge, size.pixelCount,
                                review.original.source) { job.ensureActive() }
                            try {
                                check(opened.source == review.original.source &&
                                    opened.bitmap.width == size.width && opened.bitmap.height == size.height)
                                val readTarget = { region: ProCloneRegion, pixels: IntArray ->
                                    opened.bitmap.getPixels(pixels, 0, region.width, region.left, region.top,
                                        region.width, region.height)
                                }
                                request.plan.capture(owner.revision, { job.ensureActive() }, readTarget) { region, pixels ->
                                    if (stack != null) stack.read(requireNotNull(donorBitmap), region, pixels)
                                    else readTarget(region, pixels)
                                }
                            } finally { opened.bitmap.recycle() }
                        } finally { donorBitmap?.recycle() }
                    }
                    if (cloneDonorReviewWork === request && ownsCloneDonorReview(review) &&
                        layerEditDraft === review.raw && layerEditFrame?.draft === review.raw) {
                        if (recipe == null) {
                            cloneDonorReview = review.copy(
                                issue = "The saved donor is unchanged. The existing heal was kept.")
                        } else {
                            val revised = ProLayerEditDraft(owner, owner.layer.copy(authoredHeal = recipe))
                            layerEditDraft = revised
                            cloneDonorReview = review.copy(replacement = revised, after = true, issue = null)
                        }
                    }
                }
                is ProCloneDonorReviewWork.Apply -> {
                    withContext(Dispatchers.IO) {
                        val job = currentCoroutineContext()
                        val stack = review.stack
                        if (stack != null) {
                            stack.verify(context) { job.ensureActive() }
                            if (review.kind == ProAuthoredRepairKind.HEAL) {
                                ProMaskSource.verify(context, owner.layer, review.original.source) { job.ensureActive() }
                            }
                        } else {
                            ProMaskSource.verify(context, owner.layer, review.original.source) { job.ensureActive() }
                        }
                    }
                    val draft = review.replacement
                    val frame = layerEditFrame
                    if (cloneDonorReviewWork === request && ownsCloneDonorReview(review) && review.after &&
                        draft != null && layerEditDraft === draft && frame?.draft === draft &&
                        commit(withEditedLayer(owner, draft.layer))) {
                        preview = frame.bitmap
                        cloneAlignment = null
                        closeCloneDonorReview()
                        notice = if (review.kind == ProAuthoredRepairKind.HEAL) "Heal donor revised."
                            else "Replacement donor applied."
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (declined: ProCloneStackSample.Declined) {
            if (cloneDonorReviewWork === request && ownsCloneDonorReview(review)) {
                cloneDonorReview = review.copy(issue = declined.message)
            }
        } catch (_: OutOfMemoryError) {
            if (cloneDonorReviewWork === request && ownsCloneDonorReview(review)) {
                cloneDonorReview = review.copy(issue = "Not enough memory to verify the photo. The existing donor was kept.")
            }
        } catch (_: Exception) {
            if (cloneDonorReviewWork === request && ownsCloneDonorReview(review)) {
                val issue = if (review.stack != null || request is ProCloneDonorReviewWork.Prepare) {
                    "Could not verify the sampled photo stack. The existing donor was kept."
                } else "Could not verify the original photo. The existing donor was kept."
                cloneDonorReview = review.copy(issue = issue)
            }
        } finally {
            if (cloneDonorReviewWork === request) cloneDonorReviewWork = null
        }
    }

    fun ownsGroupEdit(target: ProGroupEdit): Boolean =
        canEditDocument() && composedSection == section &&
            (section == ProSection.LAYERS || section == ProSection.MASK || section == ProSection.PIXEL) &&
            !showAdd && !showLayerProperties &&
            target.original === latestDocument && target.workId == saveTarget.workId &&
            target.revision == contentRevision && latestSession.ownerId == ownerId &&
            latestSession.contentRevision <= contentRevision && activeGroupId == target.id

    fun selectionShape(draft: ProSelection): ProSelectionShape? {
        if (!ProToolMath.valid(draft)) return null
        if (draft.kind == ProSelectionKind.LASSO) {
            return ProSelectionShape.Lasso(draft.points.map { ProSelectionPoint(it.x.toDouble(), it.y.toDouble()) })
        }
        val horizontal = draft.width.toDouble() / 2
        val vertical = draft.height.toDouble() / 2
        val left = (draft.centerX - horizontal).coerceAtLeast(0.0)
        val right = (draft.centerX + horizontal).coerceAtMost(1.0)
        val top = (draft.centerY - vertical).coerceAtLeast(0.0)
        val bottom = (draft.centerY + vertical).coerceAtMost(1.0)
        return if (draft.kind == ProSelectionKind.RECTANGLE) ProSelectionShape.Rectangle(left, top, right, bottom)
        else ProSelectionShape.Ellipse(left, top, right, bottom)
    }

    fun currentSelectionRecipe(): ProCompoundSelection? =
        compoundSelection?.takeIf { it.operations.isNotEmpty() } ?: draftSelection?.let(::selectionShape)?.let {
            ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE, it)))
        }

    fun ownsPolygon(request: ProPolygonAuthoring): Boolean =
        chrome && expanded && section == ProSection.SELECT && compoundSelection === request.selection &&
            selectionCombine == request.mode && !showSavedSelections && !showRefinement && colorRangeOwner == null &&
            polygonSelection?.owner === request.owner && ownsLayerEdit(request.owner)

    fun addPolygonVertex(owner: ProLayerEditOwner, point: BrushPoint) {
        val request = polygonSelection ?: return
        if (request.owner !== owner || !ownsPolygon(request) || point.x !in 0f..1f || point.y !in 0f..1f) return
        val vertex = ProSelectionPoint(point.x.toDouble(), point.y.toDouble())
        val next = request.draft.add(vertex)
        polygonSelection = if (next != null) request.copy(draft = next, error = null)
            else request.copy(error = if (request.draft.vertices.size == ProPolygonSelectionDraft.MAX_VERTICES)
                "This polygon has reached its vertex limit." else "Tap a different point for the next vertex.")
    }

    fun finishPolygon(request: ProPolygonAuthoring) {
        if (polygonSelection !== request || !ownsPolygon(request) || !ownsDocumentDeck()) return
        val shape = request.draft.close()
        if (shape == null) {
            polygonSelection = request.copy(error = "The edges must form an area without crossing or overlapping.")
            return
        }
        val selection = request.selection
        val next = if (selection.hasCoverageCombinations) {
            val operand = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE, shape)))
            selection.combineSaved(operand, request.mode.forCombinedCoverage())
        } else {
            try {
                ProCompoundSelection(selection.operations + ProSelectionOperation(request.mode, shape), selection.refinement)
            } catch (_: IllegalArgumentException) {
                null
            }
        }
        if (next == null) {
            polygonSelection = request.copy(error = "Undo a selection step before adding this polygon.")
            return
        }
        polygonSelection = null
        compoundSelection = next
        draftSelection = null
    }

    fun canAddPhotoMask(layer: ProLayer, strokeOnly: Boolean = false): Boolean {
        if (layer.hasFrozenPaintedPerspective && !strokeOnly) {
            if (ownsDocumentDeck() && active === layer) notice = "Link the fixed mask before adding a selection mask."
            return false
        }
        if (!layer.hasPhotoPerspective || strokeOnly &&
            ProLayerPrecision.supportsPerspectivePaintedMask(latestDocument, layer, includeIsolatedGroup = true)) return true
        if (ownsDocumentDeck() && active === layer) notice = "Reset photo perspective before adding a mask."
        return false
    }

    fun openColorRange(layer: ProLayer) {
        if (!ownsDocumentDeck() || section != ProSection.SELECT || !layer.visible || layer.opacity <= 0f ||
            !canAddPhotoMask(layer)) return
        if (layer.liquify != null) {
            notice = "Clear this photo’s Liquify strokes before applying Color range."
            return
        }
        val owner = layerEditOwner(layer) ?: return
        if (polygonSelection != null || draftSelection != null || compoundSelection?.operations?.isNotEmpty() == true) {
            notice = "Apply or clear the current selection before opening Color range."
            return
        }
        if (layer.mask != null || layer.compoundMask != null || layer.paintedMask?.subject != null ||
            layer.paintedMask?.linkedSelection != null || layer.paintedMask?.importedPixelMask != null) {
            notice = if (layer.paintedMask?.importedPixelMask != null) {
                "Use Mask to edit the imported PSD pixel mask."
            } else "Remove the existing selection mask before applying Color range."
            return
        }
        val size = layer.sourceSize
        if (size == null || layer.layerId == null || layer.nativePlacementId == null ||
            !ProColorRangeMask.supports(size)) {
            notice = "Color range needs an imported photo of up to 3 megapixels and 4,096 pixels per side."
            return
        }
        val usedPixels = owner.document.layers.sumOf(ProLayer::colorRangeMaskPixels) -
            (layer.paintedMask?.colorRange?.size?.pixelCount ?: 0L)
        if (usedPixels + size.pixelCount > ProColorRangeMask.MAX_DOCUMENT_PIXELS) {
            notice = "This project has reached its Color range mask limit."
            return
        }
        closeColorRange()
        layer.paintedMask?.colorRange?.let {
            colorRangePicks = it.picks
            colorRangeSettings = it.settings
        }
        colorRangeOwner = owner
        notice = ""
    }

    fun ownsColorRange(frame: ProColorRangeFrame): Boolean =
        section == ProSection.SELECT && colorRangeOwner === frame.owner && colorRangeFrame === frame &&
            ownsLayerEdit(frame.owner)

    fun colorRangeLayer(
        frame: ProColorRangeFrame, computed: ProColorRangeMask?, enabled: Boolean
    ): ProLayer {
        val layer = frame.owner.layer
        val basis = layer.paintedMask ?: ProPaintedMask(frame.maskId, requireNotNull(layer.layerId),
            requireNotNull(layer.nativePlacementId), frame.source)
        return layer.copy(paintedMask = basis.copy(enabled = enabled, colorRange = computed,
            colorRangeRefinement = basis.colorRangeRefinement.takeIf { computed != null }))
    }

    LaunchedEffect(colorRangeOwner) {
        val owner = colorRangeOwner ?: return@LaunchedEffect
        val layer = owner.layer
        val size = requireNotNull(layer.sourceSize)
        try {
            val frame = withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                val opened = ProMaskSource.open(context, layer, size.edge, size.pixelCount,
                    layer.boundPhotoSource()) { job.ensureActive() }
                try {
                    require(opened.source.size == size && opened.bitmap.width == size.width &&
                        opened.bitmap.height == size.height)
                    val pixels = IntArray(size.pixelCount.toInt())
                    opened.bitmap.getPixels(pixels, 0, size.width, 0, 0, size.width, size.height)
                    job.ensureActive()
                    ProColorRangeFrame(owner, opened.source, pixels,
                        layer.paintedMask?.id ?: java.util.UUID.randomUUID().toString())
                } finally { opened.bitmap.recycle() }
            }
            if (colorRangeOwner === owner && ownsLayerEdit(owner)) colorRangeFrame = frame
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (colorRangeOwner === owner) colorRangeMessage = "Could not verify the original photo."
        }
    }

    LaunchedEffect(colorRangeFrame, colorRangeSettings, colorRangePicks) {
        val frame = colorRangeFrame ?: return@LaunchedEffect
        val picks = colorRangePicks
        val settings = colorRangeSettings
        colorRangePreview = null
        if (picks.isEmpty()) return@LaunchedEffect
        try {
            val mask = withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                ProColorRangeMask.build(frame.source.size, frame.argb, settings, picks) { job.ensureActive() }
            }
            if (ownsColorRange(frame) && colorRangePicks == picks && colorRangeSettings == settings) {
                colorRangePreview = ProColorRangePreview(frame, mask)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (ownsColorRange(frame)) colorRangeMessage = "Could not find matching pixels for this sample."
        }
    }

    fun takeColorRangeSample(point: BrushPoint, width: Int, height: Int): Boolean {
        val owner = colorRangeOwner ?: return false
        if (showSavedColorRanges) return true
        val frame = colorRangeFrame?.takeIf { it.owner === owner && ownsColorRange(it) } ?: return true
        if (colorRangePicks.size >= ProColorRangeMask.MAX_PICKS) {
            colorRangeMessage = "Remove a sample before adding another."
            return true
        }
        val size = frame.source.size
        val projection = ProPaintedMaskProjection(owner.layer, width, height, size)
        val image = projection.pointAt(point.x * width, point.y * height)
        if (image == null) {
            colorRangeMessage = "Tap inside the selected photo."
            return true
        }
        val column = (image.x * size.width).toInt().coerceAtMost(size.width - 1)
        val row = (image.y * size.height).toInt().coerceAtMost(size.height - 1)
        if (frame.argb[row * size.width + column] ushr 24 == 0) {
            colorRangeMessage = "Choose a pixel with visible color."
            return true
        }
        colorRangeMessage = null
        val operation = if (colorRangePicks.isEmpty()) ProColorRangeOperation.ADD else colorRangeOperation
        colorRangePicks = colorRangePicks + ProColorRangePick(column, row, operation)
        return true
    }

    suspend fun verifyColorRangePhoto(frame: ProColorRangeFrame) = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext()
        ProMaskSource.verify(context, frame.owner.layer, frame.source) {
            job.ensureActive()
        }
    }

    LaunchedEffect(colorRangeApplying) {
        val target = colorRangeApplying ?: return@LaunchedEffect
        val frame = target.frame
        try {
            verifyColorRangePhoto(frame)
            if (colorRangeApplying !== target) return@LaunchedEffect
            colorRangeApplying = null
            if (!ownsColorRange(frame) || colorRangePreview !== target) return@LaunchedEffect
            val layer = colorRangeLayer(frame, target.coverage, enabled = true)
            if (layer == frame.owner.layer || commit(withEditedLayer(frame.owner, layer))) {
                closeColorRange()
                selectTool(ProSection.MASK)
                notice = "Color range mask applied."
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (colorRangeApplying === target) {
                colorRangeMessage = "The original photo could not be verified. No mask was applied."
            }
        } finally {
            if (colorRangeApplying === target) colorRangeApplying = null
        }
    }

    fun canUseSavedColorRanges(): Boolean =
        ownsDocumentDeck() && section == ProSection.SELECT && showSavedColorRanges && colorRangeApplying == null

    fun reviewedColorRange(): ProColorRangePreview? = colorRangePreview?.takeIf {
        ownsColorRange(it.frame) && it.coverage.settings == colorRangeSettings &&
            it.coverage.picks == colorRangePicks && it.coverage.selectedPixels > 0
    }

    fun canRecallColorRange(range: ProSavedColorRange, frame: ProColorRangeFrame?): Boolean =
        frame != null && ownsColorRange(frame) && range.belongsTo(frame.owner.layer, frame.source)

    fun recallColorRange(range: ProSavedColorRange) {
        val frame = colorRangeFrame ?: return
        if (!canUseSavedColorRanges() || colorRangeNameEdit != null || colorRangeRecall != null ||
            latestDocument.savedColorRanges.ranges.none { it === range } || !canRecallColorRange(range, frame)) return
        colorRangeMessage = null
        colorRangeRecall = ProColorRangeRecall(range, frame)
    }

    LaunchedEffect(colorRangeRecall) {
        val request = colorRangeRecall ?: return@LaunchedEffect
        val range = request.range
        try {
            verifyColorRangePhoto(request.frame)
            if (colorRangeRecall !== request || !canUseSavedColorRanges() ||
                latestDocument.savedColorRanges.ranges.none { it === range } ||
                !canRecallColorRange(range, request.frame)) return@LaunchedEffect
            colorRangeSettings = range.settings
            colorRangePicks = range.picks
            colorRangeOperation = ProColorRangeOperation.ADD
            colorRangeMessage = null
            closeSavedColorRanges()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (colorRangeRecall === request && canUseSavedColorRanges() && canRecallColorRange(range, request.frame)) {
                colorRangeMessage = "The original photo could not be verified. The current range was kept."
            }
        } finally {
            if (colorRangeRecall === request) colorRangeRecall = null
        }
    }

    fun deleteSavedColorRange(range: ProSavedColorRange) {
        if (!canUseSavedColorRanges() || colorRangeOwner != null || colorRangeNameEdit != null ||
            latestDocument.savedColorRanges.ranges.none { it === range }) return
        val next = latestDocument.savedColorRanges.remove(range.id) ?: return
        if (commit(latestDocument.copy(savedColorRanges = next))) notice = "Saved Color range deleted."
    }

    fun requestColorRangeSave(edit: ProColorRangeNameEdit) {
        if (colorRangeNameEdit !== edit || edit.pending != null || colorRangeRecall != null || !canUseSavedColorRanges() ||
            reviewedColorRange() !== edit.review) return
        val frame = edit.review.frame
        val saved = latestDocument.savedColorRanges.add(java.util.UUID.randomUUID().toString(), edit.name,
            frame.owner.layer, frame.source, edit.review.coverage)
        colorRangeNameEdit = if (saved == null) edit.copy(error = "Choose a unique name or free a saved range slot.")
            else edit.copy(pending = saved, error = null)
    }

    LaunchedEffect(colorRangeNameEdit?.takeIf { it.pending != null }) {
        val edit = colorRangeNameEdit ?: return@LaunchedEffect
        val saved = edit.pending ?: return@LaunchedEffect
        val frame = edit.review.frame
        try {
            verifyColorRangePhoto(frame)
            if (colorRangeNameEdit !== edit || !canUseSavedColorRanges() || reviewedColorRange() !== edit.review) {
                if (colorRangeNameEdit === edit) colorRangeNameEdit = null
                return@LaunchedEffect
            }
            if (commit(frame.owner.document.copy(savedColorRanges = saved))) {
                closeColorRange()
                notice = "Color range saved. Open Color range to recall it."
            } else {
                colorRangeNameEdit = edit.copy(pending = null, error = "This project cannot store another Color range.")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (colorRangeNameEdit === edit) colorRangeNameEdit = edit.copy(pending = null,
                error = "The original photo could not be verified. No range was saved.")
        }
    }

    fun canUseSavedSelections(): Boolean =
        ownsDocumentDeck() && section == ProSection.SELECT && showSavedSelections

    fun beginChannelEdit(id: String?) {
        if (!canUseSavedSelections() || channelEdit != null) return
        val existing = id?.let { target -> document.savedSelections.channels.firstOrNull { it.id == target } }
        if (id != null && existing == null) return
        val recipe = if (id == null) currentSelectionRecipe() ?: return else null
        channelEdit = ProSavedSelectionEdit(document, saveTarget.workId, contentRevision, id, recipe, existing?.name.orEmpty())
    }

    fun finishChannelEdit(target: ProSavedSelectionEdit) {
        if (channelEdit !== target || !canUseSavedSelections() || target.document !== latestDocument ||
            target.workId != saveTarget.workId || target.revision != contentRevision) return
        val saved = target.document.savedSelections
        val updated = if (target.channelId == null) {
            val recipe = target.recipe ?: return
            saved.save(java.util.UUID.randomUUID().toString(), target.name, recipe)
        } else saved.rename(target.channelId, target.name)
        if (updated == null) {
            channelEdit = target.copy(error = "Choose a unique name or free space in the selection list.")
        } else if (updated === saved || commit(target.document.copy(savedSelections = updated))) {
            channelEdit = null
            if (target.recipe != null) {
                draftSelection = null
                compoundSelection = ProCompoundSelection()
                notice = "Selection saved. Active selection cleared."
            }
        }
    }

    fun startCompoundSelection() {
        if (!ownsDocumentDeck() || section != ProSection.SELECT || compoundSelection != null) return
        val shape = draftSelection?.let(::selectionShape)
        compoundSelection = if (shape == null) ProCompoundSelection()
            else ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE, shape)))
        selectionCombine = ProSelectionCombine.REPLACE
        draftSelection = null
    }

    fun appendCompoundShape(selection: ProCompoundSelection, draft: ProSelection?) {
        val shape = draft?.let(::selectionShape)
        draftSelection = null
        if (shape == null) return
        val next = if (selection.hasCoverageCombinations) {
            if (selection !== composedSelection || showSavedSelections || showRefinement ||
                !ownsDocumentDeck()) return
            val operand = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE, shape)))
            selection.combineSaved(operand, canvasSelectionCombine)
        } else {
            try {
                ProCompoundSelection(selection.operations + ProSelectionOperation(selectionCombine, shape),
                    selection.refinement)
            } catch (_: IllegalArgumentException) {
                null
            }
        }
        if (next != null) compoundSelection = next
        else notice = "Undo a selection step before adding another shape."
    }

    fun applyCompoundSelection(layer: ProLayer, width: Int, height: Int) {
        if (!ownsDocumentDeck() || section != ProSection.SELECT || layer.paintedMask != null) return
        if (layer.liquify != null) {
            notice = "Clear this photo’s Liquify strokes before applying a linked selection mask."
            return
        }
        if (layer.advancedPrecision?.hasPerspective == true) {
            notice = if (layer.hasPhotoPerspective) {
                "Reset photo perspective to attach a linked selection. Your draft is still available."
            } else "Reset vector perspective to attach a linked selection. Your draft is still available."
            return
        }
        val owner = layerEditOwner(layer) ?: return
        val selection = compoundSelection?.takeIf { it.operations.isNotEmpty() } ?: return
        val identified = if (layer.layerId == null) layer.withNewLayerId() else layer
        val mask = ProCompoundMask.attach(selection, identified, width, height)
        if (mask == null) {
            notice = "This layer geometry cannot keep a linked selection. Your draft is still available."
            return
        }
        val updated = identified.copy(mask = null, compoundMask = mask)
        if (ownsLayerEdit(owner) && commit(withEditedLayer(owner, updated))) {
            compoundSelection = null
            draftSelection = null
            selectTool(ProSection.MASK)
            notice = "Linked layer mask applied."
        } else notice = "This project has reached its selection limit. Your draft is still available."
    }

    fun groupEdit(id: String): ProGroupEdit? {
        if (!ownsDocumentDeck() || document.layerTree?.node(id) !is ProLayerNode.Group) return null
        return ProGroupEdit(document, id, saveTarget.workId, contentRevision).takeIf(::ownsGroupEdit)
    }

    fun applyGroupEdit(target: ProGroupEdit, edit: (ProLayerTree) -> ProLayerTree?): Boolean {
        if (!ownsGroupEdit(target)) return false
        val before = target.original.layerTree ?: return false
        val next = edit(before) ?: return false
        return next != before && commit(target.original.withLayerTree(next))
    }

    fun moveOwnedGroup(group: ProHierarchyTarget.Group, offset: Int) {
        if (section != ProSection.LAYERS || grouping != null || groupOpacityEdit != null) return
        val owner = groupEdit(group.id) ?: return
        val tree = owner.original.layerTree ?: return
        val moved = tree.moveGroupStack(group.id, offset) ?: return
        val next = owner.original.withLayerTree(moved)
        val leaf = owner.original.layers.getOrNull(selected)?.layerId
        val nextSelection = leaf?.let { next.indexOfLayerId(it) } ?: -1
        if ((leaf == null || nextSelection >= 0) && ownsGroupEdit(owner) && commit(next, nextSelection = nextSelection)) {
            selected = nextSelection
            finishedOutput = false
        }
    }

    fun updateGroupMask(group: ProLayerNode.Group, transform: (ProGroupMask?) -> ProGroupMask?) {
        if (section != ProSection.MASK || activeGroup !== group || groupMaskCopy.request != null) return
        val target = groupEdit(group.id) ?: return
        groupDensityEdit = null
        groupMaskStroke = null
        val mask = transform(group.mask)
        if (mask == group.mask) return
        if (applyGroupEdit(target) { it.groupMask(group.id, mask) }) {
            if (mask?.enabled != true || mask.density == 0) groupMaskPainting = false
        } else notice = "This project cannot store another group mask edit."
    }

    fun copyPhotoRangeToGroup(group: ProLayerNode.Group, photo: ProLayer, ownsControls: () -> Boolean) {
        if (!ownsControls() || groupMaskCopy.request != null ||
            groupMaskPainting || groupMaskStroke != null || groupDensityEdit != null) return
        val owner = groupEdit(group.id) ?: return
        val photoId = photo.layerId ?: return
        groupMaskCopy.start(ProGroupMaskPhotoCopy(owner.original, owner.id, photoId,
            ownsTarget = {
                ownsControls() && ownsGroupEdit(owner) &&
                    groupMaskStroke == null && groupDensityEdit == null && !groupMaskPainting
            },
            applyMask = { mask -> applyGroupEdit(owner) { it.groupMask(owner.id, mask) } }
        ))
    }

    fun publishGroupMaskStroke(draft: ProGroupMaskStroke) {
        val pressure = draft.pressureSamples
        val flow = draft.brush.flowPercent
        if ((flow != null || pressure?.any { it != 255 } == true) && pressure?.all { it == 0 } != true) {
            val reserve = ProMaskPressureReplay.reserve(draft.points, draft.brush.radius, draft.mask.artboard)
            if (reserve > ProMaskPressureReplay.MAX_DABS ||
                ProMath.maskDabCount(draft.owner.original) + reserve > ProMaskPressureReplay.MAX_DOCUMENT_DABS) {
                groupMaskStroke = null
                notice = if (flow != null) "This stroke exceeds the mask brush limit. Try a shorter stroke."
                    else "This pen stroke exceeds the mask pressure budget. Try a shorter stroke."
                return
            }
        }
        groupMaskStroke = draft
    }

    fun startGroupMaskStroke(group: ProLayerNode.Group?, point: BrushPoint, input: ProBrushInput): Boolean {
        if (section != ProSection.MASK || !composedGroupMaskPainting || !groupMaskPainting ||
            group == null || groupMaskStroke != null || group.opacity == 0f) return false
        val mask = group.mask?.takeIf { it.enabled && it.density > 0 } ?: return false
        val owner = groupEdit(group.id) ?: return false
        val tree = owner.original.layerTree ?: return false
        if (tree.node(group.id) !== group || !tree.canEdit(group.id)) return false
        if (mask.coverage.strokes.size >= ProMaskCoverage.MAX_STROKES ||
            mask.coverage.strokes.sumOf { it.points.size } >= ProMaskCoverage.MAX_POINTS ||
            ProMath.paintedPointCount(document) >= ProMath.MAX_PAINTED_POINTS) {
            notice = "This mask is full. Undo a stroke before painting again."
            return false
        }
        val sample = mask.pointAt(point.x.toDouble(), point.y.toDouble()) ?: return false
        groupDensityEdit = null
        val brush = groupMaskBrush
        val pressure = input.maskPenPressure?.takeIf { brush.penPressure }?.let { listOf(it) }
        publishGroupMaskStroke(ProGroupMaskStroke(
            owner, mask, brush, listOf(sample), pressure))
        return true
    }

    fun extendGroupMaskStroke(point: BrushPoint, input: ProBrushInput) {
        val draft = groupMaskStroke ?: return
        if (!ownsGroupEdit(draft.owner) || section != ProSection.MASK || !groupMaskPainting) {
            groupMaskStroke = null
            return
        }
        val sample = draft.mask.pointAt(point.x.toDouble(), point.y.toDouble()) ?: return
        val pressure = draft.pressureSamples?.let { input.maskPenPressure ?: it.last() }
        if (sample == draft.points.last() && pressure == draft.pressureSamples?.last()) return
        val points = draft.points + sample
        if (points.size > ProMaskCoverage.MAX_POINTS_PER_STROKE ||
            draft.mask.coverage.strokes.sumOf { it.points.size } + points.size > ProMaskCoverage.MAX_POINTS ||
            ProMath.paintedPointCount(draft.owner.original) + points.size > ProMath.MAX_PAINTED_POINTS) {
            groupMaskStroke = null
            notice = "The stroke exceeded this mask’s capacity. Try a shorter stroke."
            return
        }
        val pressures = draft.pressureSamples?.let { it + requireNotNull(pressure) }
        publishGroupMaskStroke(draft.copy(points = points, pressureSamples = pressures))
    }

    fun finishGroupMaskStroke(cancel: Boolean) {
        val draft = groupMaskStroke ?: return
        groupMaskStroke = null
        if (cancel || section != ProSection.MASK || !groupMaskPainting) return
        val mask = draft.maskedGroup() ?: return
        applyGroupEdit(draft.owner) { it.groupMask(draft.owner.id, mask) }
    }

    fun ownsGroupFilterEditor(editor: ProGroupFilterEditor): Boolean =
        groupFilterEditor === editor && section == ProSection.PIXEL && ownsDocumentDeck() &&
            activeGroupId == editor.groupId && selectedOrderedEffect == editor.effectId &&
            editor.workId == saveTarget.workId && editor.sourceRevision == sourceRevision &&
            !finishedOutput && !showFile && !showHelp && !showProjects && !showSave && !showExport &&
            !showExportRecovery && !confirmDelete && pendingSavedDelete == null && pendingReplace == null &&
            linkedOriginalsRequest == null && addPickerOwner == null && editor.mask(document) != null

    fun openGroupFilterMask(group: ProLayerNode.Group, effectId: String) {
        if (section != ProSection.PIXEL || groupEdit(group.id) == null) return
        val effect = group.effectStack?.effects?.singleOrNull { it.id == effectId } ?: return
        if (!effect.acceptsGroupMask) return
        val existing = effect.groupMask
        val mask = existing ?: ProGroupMask(java.util.UUID.randomUUID().toString(),
            group.id, ProMath.intendedCanvasSize(document))
        if (existing == null) {
            val next = document.withGroupEffectMask(group.id, effect.id, null, mask) ?: return
            if (!commit(next)) {
                notice = "This project cannot store another effect mask."
                return
            }
        }
        selectedOrderedEffect = effect.id
        groupFilterEditor = ProGroupFilterEditor(group.id, effect.id, mask.id, saveTarget.workId, sourceRevision)
    }

    fun startGroupFilterStroke(point: BrushPoint, input: ProBrushInput): Boolean {
        val editor = groupFilterEditor ?: return false
        return ownsGroupFilterEditor(editor) && editor.begin(document, point, input)
    }

    fun extendGroupFilterStroke(point: BrushPoint, input: ProBrushInput) {
        val editor = groupFilterEditor ?: return
        if (!ownsGroupFilterEditor(editor)) editor.cancelStroke()
        else if (!editor.extend(document, point, input)) {
            notice = "This stroke exceeds the mask brush limit. Try a shorter stroke."
        }
    }

    fun finishGroupFilterStroke(cancel: Boolean) {
        val editor = groupFilterEditor ?: return
        val next = editor.finish(document, cancel || !ownsGroupFilterEditor(editor)) ?: return
        if (!commit(next)) notice = "This project cannot store another effect mask edit."
    }

    fun toggleGrouping(target: ProHierarchyTarget) {
        val before = grouping ?: return
        val tree = before.editable.layerTree ?: return
        if (!ownsDocumentDeck() || showArrangement || before.original !== latestDocument ||
            !tree.canEdit(target.id)) return
        val targets = if (target in before.targets) before.targets - target else before.targets + target
        if (targets.isEmpty() || tree.owningSiblings(targets.mapTo(mutableSetOf()) { it.id }) != null) {
            grouping = before.copy(targets = targets)
        }
    }

    fun beginArrangement(selection: ProHierarchySelection, action: ProArrangementAction) {
        if (!ownsDocumentDeck() || !showArrangement || grouping !== selection ||
            selection.original !== latestDocument || arrangementRequest != null) return
        arrangementRequest = ProArrangementRequest(selection, history, saveTarget.workId, contentRevision, action)
    }

    LaunchedEffect(arrangementRequest) {
        val request = arrangementRequest ?: return@LaunchedEffect
        val selection = request.selection
        val selectedIds = selection.targets.mapTo(mutableSetOf()) { it.id }
        try {
            val result = withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                ProLayerArrangement.arrange(selection.editable, selectedIds, request.action, { job.ensureActive() }) {
                        probe, size, checkActive ->
                    ProRaster.renderBoundSources(context, probe, size.width, size.height,
                        preview = false, cancel = checkActive)
                }
            }
            if (arrangementRequest !== request) return@LaunchedEffect
            arrangementRequest = null
            if (!showArrangement || section != ProSection.LAYERS || grouping !== selection ||
                selection.original !== latestDocument || request.history !== history ||
                request.workId != saveTarget.workId || request.revision != contentRevision ||
                latestSession.ownerId != ownerId || latestSession.contentRevision > contentRevision) return@LaunchedEffect
            when (result) {
                is ProArrangementResult.Declined -> notice = result.message
                ProArrangementResult.Unchanged -> notice = "The selected items already have that arrangement."
                is ProArrangementResult.Applied -> {
                    val next = if (selection.original.layerTree != null) result.document else {
                        val originals = selection.original.layers
                        val moved = result.document.layers
                        check(originals.size == moved.size)
                        selection.original.copy(layers = originals.zip(moved) { original, updated ->
                            if (original.x == updated.x && original.y == updated.y) original
                            else original.copy(x = updated.x, y = updated.y)
                        })
                    }
                    if (commit(next)) {
                        grouping = selection.copy(original = next, editable = result.document)
                        notice = if (request.action.distributes) "Selected items distributed." else "Selected items aligned."
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            if (arrangementRequest === request) notice = "Not enough memory to measure the selected items."
        } catch (_: Exception) {
            if (arrangementRequest === request) notice = "Could not measure the selected items. Their positions were kept."
        } finally {
            if (arrangementRequest === request) arrangementRequest = null
        }
    }

    fun createGroup() {
        val before = grouping ?: return
        if (!ownsDocumentDeck() || showArrangement || before.original !== latestDocument) return
        val id = java.util.UUID.randomUUID().toString()
        val tree = before.editable.layerTree?.group(before.targets.map { it.id }.toSet(), id, "Group") ?: return
        if (commit(before.editable.withLayerTree(tree))) {
            clearToolDrafts()
            activeGroupId = id
            finishedOutput = false
        }
    }

    fun selectHierarchy(target: ProHierarchyTarget) {
        if (!ownsDocumentDeck() || grouping != null || document.layerTree?.node(target.id) == null) return
        when (target) {
            is ProHierarchyTarget.Leaf -> selectLayer(document.indexOfLayerId(target.id))
            is ProHierarchyTarget.Group -> {
                clearToolDrafts()
                activeGroupId = target.id
                finishedOutput = false
            }
        }
    }

    fun changeGroupOpacity(group: ProHierarchyTarget.Group, value: Float) {
        val target = groupEdit(group.id) ?: return
        if (target.original.layerTree?.canEdit(group.id) == true && value in 0f..1f) groupOpacityEdit = target to value
    }

    fun finishGroupOpacity(group: ProHierarchyTarget.Group) {
        val (target, value) = groupOpacityEdit ?: return
        if (group.id != target.id || !ownsDocumentDeck()) return
        groupOpacityEdit = null
        applyGroupEdit(target) { it.groupOpacity(target.id, value) }
    }

    fun changeLayer(transformer: (ProLayer) -> ProLayer, sliding: Boolean = false) {
        // Canvas edits still work when the deck is collapsed.
        if (composedSection != section || composedLayerProperties != showLayerProperties ||
            sliderControl !== latestSliderControl) return
        val current = latestDocument.layers.getOrNull(selected) ?: return
        if (sliding) {
            if (!ownsActiveDeck()) return
            val existing = layerEditDraft
            if (existing != null) {
                if (existing.sliderControl !== sliderControl || !ownsLayerEdit(existing.owner)) return
                val updated = transformer(existing.layer)
                if (updated != existing.layer &&
                    canChangeFixedEffectMaskGeometry(updated, existing.owner.document.canvasAspectRatio)) {
                    layerEditDraft = existing.copy(layer = updated)
                }
            } else {
                if (current !== active) return
                val owner = layerEditOwner(current) ?: return
                val updated = transformer(current)
                if (updated != current && canChangeFixedEffectMaskGeometry(updated, owner.document.canvasAspectRatio)) {
                    layerEditDraft = ProLayerEditDraft(owner, updated, sliderControl)
                }
            }
        } else {
            if (current !== active) return
            val owner = layerEditOwner(current) ?: return
            val updated = transformer(current)
            if (updated != current) commit(withEditedLayer(owner, updated))
        }
    }

    fun changeLayer(transformer: (ProLayer) -> ProLayer) {
        changeLayer(transformer, false)
    }

    fun finishSlider() {
        if (!ownsActiveDeck()) return
        layerEditDraft?.takeIf { it.sliderControl === sliderControl }
            ?.let { finishLayerEdit(it, cancel = false) }
    }

    fun changePhotoMaskDensity(owner: ProLayerEditOwner, mask: ProPaintedMask, value: Int?) {
        if (section != ProSection.MASK || maskTarget != ProEditableMaskTarget.MASK || maskStroke != null ||
            owner.layer.paintedMask !== mask || !mask.enabled || !ownsDocumentDeck() || !ownsLayerEdit(owner) ||
            finishedOutput || showFile || showHelp || showProjects || showSave || showExport ||
            showExportRecovery || confirmDelete || pendingSavedDelete != null ||
            pendingReplace != null || linkedOriginalsRequest != null || addPickerOwner != null) return
        if (value == null) finishSlider()
        else changeLayer({ it.copy(paintedMask = mask.copy(density = value)) }, true)
    }

    fun cancelDeckSlider() {
        pendingEffectSlider = null
        groupOpacityEdit = null
        groupDensityEdit = null
        groupMaskStroke = null
        layerEditDraft?.takeIf { it.sliderControl != null }?.let { finishLayerEdit(it, cancel = true) }
    }

    fun addLayer(layer: ProLayer) {
        if (!canEditDocument()) return
        val next = ProMath.insert(document, layer)
        if (next == null) { notice = "A project supports up to 12 layers."; return }
        val creationSetup = document.sourceCanvasSetup ?: ProCanvasSetup.from(document)
        if (!commit(next.copy(sourceCanvasSetup = creationSetup), resetDocument ?: ProDocument())) return
        finishedOutput = false
        selectLayer(next.layers.lastIndex)
        expanded = true
        section = when (layer.kind) {
            ProLayerKind.SHAPE -> ProSection.STYLE
            ProLayerKind.DRAWING -> ProSection.PAINT
            ProLayerKind.ADJUSTMENT -> ProSection.GRADE
            else -> ProSection.LAYERS
        }
    }
    fun addCreative(kind: ProLayerKind) {
        val label = when (kind) {
            ProLayerKind.SHAPE -> "Shape layer"
            ProLayerKind.DRAWING -> "Paint layer"
            ProLayerKind.ADJUSTMENT -> "Adjustment layer"
            else -> error("Expected an editable composition layer")
        } + " " + (document.layers.size + 1)
        val edits = if (kind == ProLayerKind.SHAPE) {
            EditDocument(creative = CreativeDocument(
                shapes = listOf(ShapeOverlay(kind = ShapeKind.RECTANGLE, color = 0xFF111111.toInt()))))
        } else EditDocument()
        addLayer(ProLayer(uri = "", kind = kind, edits = edits, name = label).withNewLayerId())
        showAdd = false
    }

    fun addCubicPath() {
        if (!ownsDocumentDeck() || !showAdd) return
        val reference = ProMath.intendedCanvasSize(document).within(ProMath.MAX_EXPORT_EDGE, 16_777_216)
        val id = java.util.UUID.randomUUID().toString()
        val nodes = listOf(
            ProCubicNode(java.util.UUID.randomUUID().toString(), ProGeometryPoint(.10, .75),
                outgoing = ProGeometryPoint(.10, .05)),
            ProCubicNode(java.util.UUID.randomUUID().toString(), ProGeometryPoint(.90, .75),
                incoming = ProGeometryPoint(.90, .05))
        )
        val contour = ProCubicContour(java.util.UUID.randomUUID().toString(), closed = false, nodes = nodes)
        val stroke = ProVectorStroke(FIRST_CUBIC_STROKE,
            (minOf(reference.width, reference.height) * .05).coerceIn(.5, 128.0), ProVectorCap.ROUND)
        val path = ProCubicPath(java.util.UUID.randomUUID().toString(), id, reference,
            listOf(contour), ProVectorStyle(stroke = stroke))
        addLayer(ProLayer("", name = "Cubic path " + (document.layers.size + 1),
            kind = ProLayerKind.SHAPE, aspect = reference.aspect, layerId = id, cubicPath = path))
        showAdd = false
    }

    fun canCaptureSettledContext(): Boolean {
        if (section !in setOf(ProSection.LAYERS, ProSection.MASK, ProSection.PIXEL) ||
            !canEditDocument() || showingFinishedOutput ||
            latestDocument !== document || latestSession.ownerId != ownerId ||
            latestSession.saveTarget.workId != saveTarget.workId ||
            latestSession.contentRevision != contentRevision || latestSession.sourceRevision != sourceRevision ||
            composedContentRevision != contentRevision || composedSection != section) return false
        if (showFile || showHelp || showProjects || showSave || showExport || showExportRecovery ||
            confirmDelete || pendingSavedDelete != null || pendingReplace != null || retrySave != null ||
            inlineSaveAcknowledgement != null || projectDialogs.saveRejectedTarget.value != null ||
            linkedOriginalsRequest != null || addPickerOwner != null || exportLaunchId != null ||
            packageReviewOwner != null || showAdd || showLayerProperties || showArrangement ||
            rename != null || renameGroup != null || grouping != null || groupOffset != null) return false
        if (dragStart != null || layerEditDraft != null || preciseTarget != null || advancedTransformOwner != null ||
            activeStroke != null || selectionStart != null || selectionBeforeDrag != null ||
            groupOpacityEdit != null || groupDensityEdit != null || groupMaskStroke != null ||
            groupMaskCopy.request != null || groupMaskPainting || pendingEffectSlider != null ||
            maskStroke != null || maskPreparation != null || effectMaskStroke != null ||
            groupFilterEditor != null || effectMaskEditor != null || effectMaskRequest != null ||
            effectMaskRangeCopy != null || effectMaskBaseEdit != null || showOrderedEffects ||
            canvasSizeEdit != null || cubicEditing != null || cubicGesture != null || cubicBooleanDraft != null) return false
        if (showSavedSelections || showSavedColorRanges || showRefinement || channelEdit != null ||
            draftSelection != null || compoundSelection != null || polygonSelection != null ||
            colorRangeNameEdit != null || colorRangeRecall != null || colorRangeOwner != null ||
            colorRangeRefinementReview != null || colorRangeRefinementApply != null ||
            maskCorrectionReview != null || maskCorrectionApply != null ||
            insetBevelOpening != null || insetBevelDraft != null || insetBevelApply != null ||
            cloneGesture != null || cloneDonorRequest != null || cloneDonorReview != null ||
            cloneDonorReviewWork != null || fillReview != null || fillApplication != null ||
            retouchSource != null || retouchSourceImage != null ||
            subjectStroke != null || subjectTask != null || subjectOpacityEdit != null ||
            subjectDefringe != null || hasUnappliedSubjectGuides() ||
            localTone.isOpen || localTone.working || liquifyState.showLiquify ||
            liquifyState.liquifyOpening != null || liquifyState.liquifyStroke != null ||
            liquifyState.liquifyAreaCapture != null || liquifyState.liquifyStrengthEdit != null ||
            liquifyState.retextureEdit != null || liquifyState.retextureGesture != null ||
            liquifyState.retextureApplying != null) return false
        return true
    }

    fun captureSettledContext(): NativeProViewContext? {
        val tool = when (section) {
            ProSection.LAYERS -> NativeProContextTool.LAYERS
            ProSection.MASK -> NativeProContextTool.MASK
            ProSection.PIXEL -> NativeProContextTool.PIXEL
            else -> return null
        }
        val groupId = activeGroupId
        val target = when {
            groupId != null -> {
                if (document.layerTree?.node(groupId) !is ProLayerNode.Group) return null
                NativeProViewTarget.Group(groupId)
            }
            selected < 0 -> return NativeProViewContext.neutral(saveTarget.workId, contentRevision, sourceRevision)
            document.layers.isEmpty() -> {
                if (tool != NativeProContextTool.LAYERS) return null
                NativeProViewTarget.None
            }
            else -> NativeProViewTarget.Leaf(document.layers.getOrNull(selected)?.layerId ?: return null)
        }
        val view = if (target == NativeProViewTarget.None) null else
            NativeProContextViewport(viewport.zoom, viewport.x, viewport.y, ProCanvasSetup.from(document))
        return NativeProViewContext(saveTarget.workId, contentRevision, sourceRevision, target, tool, view)
            .takeIf { it.normalizedFor(document, saveTarget.workId, contentRevision, sourceRevision) === it }
    }

    fun settledContextForSnapshot(): NativeProViewContext? {
        if (canCaptureSettledContext()) return captureSettledContext()
        if (retainedContextDocument !== document || latestSession.ownerId != ownerId ||
            latestSession.saveTarget.workId != saveTarget.workId ||
            latestSession.contentRevision != contentRevision || latestSession.sourceRevision != sourceRevision) return null
        return retainedSettledContext?.takeIf {
            it.normalizedFor(document, saveTarget.workId, contentRevision, sourceRevision) === it
        }?.let {
            if (it.selectionUnavailable) it.copy(selectionUnavailable = false) else it
        }
    }

    fun workspaceSnapshot(): ProWorkspaceSession {
        val settled = settledContextForSnapshot()
        val snapshot = ProWorkspaceSession(
            documentEstablished = documentEstablished || resetDocument != null ||
                document.layers.isNotEmpty() || history.undo.isNotEmpty() || history.redo.isNotEmpty(),
            selectedLayer = selected.coerceIn(0, document.layers.lastIndex.coerceAtLeast(0)),
            section = section, transform = transform, viewport = viewport,
            viewportAspect = document.canvasAspectRatio, history = history, resetDocument = resetDocument,
            chromeVisible = chrome, panelExpanded = expanded,
            layerPropertiesOpen = section == ProSection.LAYERS && showLayerProperties,
            brushColor = brushColor, brushSize = brushSize, brushOpacity = brushOpacity,
            brushDynamicsEnabled = brushDynamicsEnabled, brushSettings = brushSettings,
            brushStylusTilt = brushStylusTilt, moveGuideSnap = moveGuideSnap, artboardRulers = artboardRulers,
            eraserMode = eraserMode, selectionKind = selectionKind, retouchKind = retouchKind,
            retouchRadius = retouchRadius, retouchStrength = retouchStrength,
            saveTarget = saveTarget, nextWorkId = nextWorkId, entryDocument = entryDocument,
            baselines = baselines, ownerId = ownerId, contentRevision = contentRevision,
            sourceRevision = sourceRevision, settledContext = settled,
            settledContextDocument = document.takeIf { settled != null }
        )
        // Echo new local clocks first. Only the matching composition can authorize a checkpoint.
        val incoming = latestSession
        if (latestDocument !== document || composedContentRevision != contentRevision ||
            incoming.ownerId != ownerId || incoming.nativeOwnerKey() != snapshot.nativeOwnerKey() ||
            incoming.saveTarget.workId != saveTarget.workId || incoming.contentRevision != contentRevision ||
            incoming.sourceRevision != sourceRevision) return snapshot
        return snapshot.copy(checkpointBinding = ProCheckpointBinding(document, snapshot))
    }

    fun readySnapshot(): ProWorkspaceSession? {
        val snapshot = workspaceSnapshot()
        if (snapshot.isCheckpointReadyFor(document)) return snapshot
        notice = "Your latest edit is still settling. Try again."
        return null
    }

    fun persistSession() { onSession(workspaceSnapshot()) }

    fun installMetadata(next: ProWorkspaceSession) {
        clearToolDrafts()
        history = next.history
        resetDocument = next.resetDocument
        saveTarget = next.saveTarget
        entryDocument = next.entryDocument ?: entryDocument
        baselines = next.baselines
        nextWorkId = next.nextWorkId
        val view = next.settledContext?.takeIf { next.settledContextDocument === document }
            ?.normalizedFor(document, next.saveTarget.workId, next.contentRevision, next.sourceRevision)
        selected = if (view?.target == NativeProViewTarget.None) -1 else next.selectedLayer
        if (view?.target == NativeProViewTarget.None) {
            retainedSettledContext = if (view.selectionUnavailable) view.copy(selectionUnavailable = false) else view
            retainedContextDocument = document
        }
    }

    fun cancelGesture(): Boolean {
        val before = dragStart
        val hadDraft = groupOpacityEdit != null || groupDensityEdit != null || groupMaskStroke != null ||
            groupMaskCopy.request != null ||
            subjectStroke != null || subjectTask != null || cubicGesture != null ||
            cloneGesture != null || cloneCapture != null || cloneDonorReview != null || fillReview != null ||
            effectMaskStroke != null || groupFilterEditor?.drawing == true ||
            maskCorrectionReview != null || colorRangeRefinementReview != null ||
            insetBevelOpening != null || insetBevelDraft != null || localTone.drawing ||
            liquifyState.liquifyStroke != null || liquifyState.liquifyApplying != null || liquifyState.liquifyAreaCapture != null ||
            liquifyState.liquifyStrengthEdit != null || liquifyState.retextureGesture != null ||
            layerEditDraft?.takeUnless { it.owner === liquifyState.retextureEdit?.owner } != null ||
            before != null || activeStroke != null || selectionStart != null
        if (!hadDraft) return false
        closeAdvancedTransform()
        closeMaskCorrectionReview()
        closeColorRangeRefinement()
        closeCloneDonorReview()
        closeFillReview()
        pendingEffectSlider = null
        closeInsetBevel()
        localTone.drawingOff()
        cubicGesture = null
        cloneGesture = null
        cloneCapture = null
        groupFilterEditor?.cancelStroke()
        effectMaskStroke = null
        liquifyState.liquifyStroke = null
        liquifyState.liquifyAreaCapture = null
        closeLiquifyStrengthEdit()
        liquifyState.liquifyApplying = null
        liquifyState.retextureGesture = null
        subjectStroke = null
        cancelSubjectTask()
        groupOpacityEdit = null
        groupDensityEdit = null
        groupMaskStroke = null
        groupMaskCopy.clear()
        if (layerEditDraft?.owner !== liquifyState.retextureEdit?.owner) layerEditDraft = null
        maskStroke = null
        dragStart = null
        activeStroke = null
        brushFrame = null
        if (selectionStart != null) {
            draftSelection = if (before?.document === latestDocument) selectionBeforeDrag else null
        }
        selectionStart = null
        selectionBeforeDrag = null
        return true
    }

    fun invertCompoundSelection(layer: ProLayer, selection: ProCompoundSelection) {
        if (!ownsDocumentDeck() || section != ProSection.SELECT ||
            compoundSelection !== selection || layerEditOwner(layer) == null) return
        val next = selection.invertStep()
        if (next == null) {
            notice = "Undo a selection step before inverting."
            return
        }
        cancelGesture()
        compoundSelection = next
    }

    fun beginPolygon(layer: ProLayer, selection: ProCompoundSelection) {
        if (!ownsDocumentDeck() || section != ProSection.SELECT || polygonSelection != null ||
            compoundSelection !== selection || showSavedSelections || showRefinement || colorRangeOwner != null) return
        val owner = layerEditOwner(layer) ?: return
        if (!selection.hasCoverageCombinations && selection.hasRefinedInversion) {
            notice = "Undo the inversion after refinement before adding shapes."
            return
        }
        cancelGesture()
        polygonSelection = ProPolygonAuthoring(owner, selection, selectionCombine)
    }

    fun updateCubicPoint(point: BrushPoint) {
        val gesture = cubicGesture ?: return
        val draft = layerEditDraft?.takeIf { it.owner === gesture.owner } ?: return
        if (cubicEditing != gesture.editing || section != ProSection.STYLE || !ownsLayerEdit(gesture.owner)) return
        val path = gesture.owner.layer.cubicPath ?: return
        val node = gesture.editing.node(path) ?: return
        val local = gesture.artboardToLocal.map(ProGeometryPoint(
            (point.x * gesture.width).toDouble(), (point.y * gesture.height).toDouble()))
        val revised = local?.let { position ->
            try {
                when (gesture.editing.part) {
                    ProCubicPointPart.ANCHOR -> {
                        fun moved(handle: ProGeometryPoint?) = handle?.let {
                            ProGeometryPoint(it.x + position.x - node.anchor.x, it.y + position.y - node.anchor.y)
                        }
                        path.replaceNode(gesture.editing.target, node.copy(anchor = position,
                            incoming = moved(node.incoming), outgoing = moved(node.outgoing)))
                    }
                    ProCubicPointPart.INCOMING ->
                        path.moveHandle(gesture.editing.target, ProCubicHandle.INCOMING, position)
                    ProCubicPointPart.OUTGOING ->
                        path.moveHandle(gesture.editing.target, ProCubicHandle.OUTGOING, position)
                }
            } catch (_: IllegalArgumentException) { null }
        }
        if (revised != null && revised != draft.layer.cubicPath) {
            layerEditDraft = draft.copy(layer = gesture.owner.layer.copy(cubicPath = revised))
        }
        cubicGesture = gesture.copy(accepted = revised != null)
    }

    fun beginCubicPoint(editing: ProCubicEditing, point: BrushPoint, width: Int, height: Int): Boolean {
        val layer = active ?: return false
        val path = layer.cubicPath ?: return false
        if (section != ProSection.STYLE || cubicEditing != editing || editing.node(path) == null ||
            cubicBooleanDraft?.let(::ownsCubicBoolean) == true || layerEditDraft != null || preciseTarget != null || !layer.visible || layer.opacity <= 0f) return false
        val owner = layerEditOwner(layer) ?: return false
        val projection = layer.cubicProjection(width, height) ?: return false
        cubicGesture = ProCubicGesture(owner, editing, projection.artboardToLocal, width, height)
        layerEditDraft = ProLayerEditDraft(owner, layer)
        updateCubicPoint(point)
        return true
    }

    fun finishCubicPoint(cancel: Boolean) {
        val gesture = cubicGesture ?: return
        cubicGesture = null
        val draft = layerEditDraft?.takeIf { it.owner === gesture.owner } ?: return
        if (!cancel && !gesture.accepted && ownsLayerEdit(gesture.owner)) {
            notice = if (gesture.editing.part == ProCubicPointPart.ANCHOR) "Place the anchor inside the path frame."
                else "Place the handle closer to the path."
        }
        val unsupported = !cancel && gesture.accepted && ownsLayerEdit(gesture.owner) &&
            draft.layer.cubicPath?.let { !ProCubicPathRaster.canBuildOutline(it) } == true
        if (unsupported) notice = "These outlines could not be combined."
        finishLayerEdit(draft, cancel || unsupported || !gesture.accepted || cubicEditing != gesture.editing)
    }

    fun updateCubicStyle(path: ProCubicPath, update: (ProCubicPath) -> ProCubicPath?) {
        if (!ownsDocumentDeck() || section != ProSection.STYLE || active?.cubicPath !== path ||
            cubicBooleanDraft?.let(::ownsCubicBoolean) == true) return
        if (cubicGesture != null) cancelGesture()
        val revised = update(path)
        if (revised == null) notice = "This edit exceeds the path's geometry limits."
        else if (!ProCubicPathRaster.canBuildOutline(revised)) notice = "These outlines could not be combined."
        else changeLayer { it.copy(cubicPath = revised) }
    }

    fun booleanControlsInForeground() = !finishedOutput &&
        !showFile && !showHelp && !showProjects && !showSave && !showExport && !showExportRecovery &&
        !showAdd && !confirmDelete && pendingSavedDelete == null && pendingReplace == null &&
        linkedOriginalsRequest == null && addPickerOwner == null

    fun beginCubicBoolean(layer: ProLayer, path: ProCubicPath, selectedContourId: String, addOutline: Boolean) {
        if (!ownsDocumentDeck() || section != ProSection.STYLE || layer.cubicPath !== path ||
            cubicGesture != null || cubicBooleanDraft?.let(::ownsCubicBoolean) == true) return
        if (!booleanControlsInForeground()) return
        val owner = layerEditOwner(layer) ?: return
        val operation = path.booleanOperation
        val kind = operation?.kind ?: ProCubicBooleanKind.DIFFERENCE
        val keepId = operation?.takeIf { it.kind == ProCubicBooleanKind.DIFFERENCE }?.firstContourId ?: selectedContourId
        val added = if (path.contours.size == 1 || addOutline) path.newCutoutOutline() ?: return else null
        if (path.withBoolean(kind, keepId, added) == null) {
            notice = "These outlines exceed the path geometry or dash limit."
            return
        }
        cubicBooleanDraft = ProCubicBooleanDraft(owner, path, added, keepId, kind)
    }

    fun applyCubicBoolean(draft: ProCubicBooleanDraft) {
        if (!ownsDocumentDeck() || !ownsCubicBoolean(draft)) return
        if (!booleanControlsInForeground()) return
        val added = if (draft.kind == ProCubicBooleanKind.UNION) draft.added?.let { draft.source.placeUnionOutline(it) }
            else draft.added
        val revised = draft.source.withBoolean(draft.kind, draft.keepId, added)
        if (revised == null || !ProCubicPathRaster.canBuildOutline(revised)) {
            notice = "These outlines could not be combined."
            return
        }
        if (revised !== draft.source && !commit(withEditedLayer(draft.owner, draft.owner.layer.copy(cubicPath = revised)))) {
            notice = "This outline operation exceeds the project limits."
            return
        }
        cubicBooleanDraft = null
    }

    fun editCubicTopology(path: ProCubicPath, editing: ProCubicEditing, split: Boolean) {
        if (!ownsDocumentDeck() || cubicEditing != editing || editing.part != ProCubicPointPart.ANCHOR ||
            cubicBooleanDraft?.let(::ownsCubicBoolean) == true || cubicGesture != null) return
        val layer = active?.takeIf { it.cubicPath === path } ?: return
        val owner = layerEditOwner(layer) ?: return
        val contour = path.contours.firstOrNull { it.id == editing.target.contourId } ?: return
        val currentIndex = contour.nodes.indexOfFirst { it.id == editing.target.nodeId }
        if (currentIndex < 0) return
        val nextId = if (split) java.util.UUID.randomUUID().toString()
            else contour.nodes.getOrNull(currentIndex + 1)?.id ?: contour.nodes[currentIndex - 1].id
        val revised = if (split) path.splitAfter(editing.target, nextId)
            else path.removeNode(editing.target)
        if (revised == null || !ProCubicPathRaster.canBuildOutline(revised) ||
            !commit(withEditedLayer(owner, layer.copy(cubicPath = revised)))) {
            notice = "This node edit exceeds the path or project limits."
            return
        }
        cubicEditing = ProCubicEditing(editing.target.copy(nodeId = nextId))
    }

    fun removeCubicContour(path: ProCubicPath, editing: ProCubicEditing) {
        if (!ownsDocumentDeck() || section != ProSection.STYLE || cubicEditing !== editing ||
            !booleanControlsInForeground() || cubicBooleanDraft?.let(::ownsCubicBoolean) == true ||
            cubicGesture != null) return
        val layer = active?.takeIf { it.cubicPath === path } ?: return
        val owner = layerEditOwner(layer) ?: return
        val index = path.contours.indexOfFirst { it.id == editing.target.contourId }
        if (index < 0) return
        val revised = path.removeContour(editing.target.contourId) ?: return
        if (!ProCubicPathRaster.canBuildOutline(revised) ||
            !commit(withEditedLayer(owner, layer.copy(cubicPath = revised)))) {
            notice = "Removing this outline would exceed the path or project limits."
            return
        }
        val next = revised.contours[index.coerceAtMost(revised.contours.lastIndex)]
        cubicEditing = ProCubicEditing(editing.target.copy(contourId = next.id, nodeId = next.nodes.first().id))
    }

    fun editableHierarchy(source: ProDocument): ProDocument {
        if (source.layerTree != null) return source
        val identified = source.copy(layers = source.layers.map { layer ->
            if (layer.layerId == null) layer.withNewLayerId() else layer
        })
        val tree = ProLayerTree(identified.layers.map { ProLayerNode.Layer(requireNotNull(it.layerId)) })
        return identified.withLayerTree(tree)
    }

    fun startGrouping() {
        if (!ownsDocumentDeck() || grouping != null || document.layers.size < 2) return
        cancelGesture()
        showArrangement = false
        grouping = ProHierarchySelection(document, editableHierarchy(document))
    }

    fun setSelectedVisibility(selection: ProHierarchySelection, visible: Boolean) {
        if (!ownsDocumentDeck() || section != ProSection.LAYERS || showArrangement ||
            grouping !== selection || selection.original !== latestDocument ||
            showFile || showHelp || showProjects || showSave || showExport ||
            showExportRecovery || confirmDelete || pendingSavedDelete != null || pendingReplace != null) return
        val ids = selection.targets.mapTo(mutableSetOf()) { it.id }
        val edited = selection.editable.withSelectedVisibility(ids, visible) ?: return
        if (edited == selection.editable) return
        if (cancelGesture()) return
        val next = if (selection.original.layerTree != null) edited else {
            val layers = selection.original.layers.zip(edited.layers) { original, updated ->
                if (original.visible == updated.visible) original else original.copy(visible = updated.visible)
            }
            selection.original.copy(layers = layers)
        }
        if (!ProRaster.supportsGroupComposition(next, ProMath.intendedCanvasSize(next))) {
            notice = "The selected layers would exceed the group rendering budget."
            return
        }
        if (commit(next)) {
            grouping = selection.copy(original = next, editable = edited)
            finishedOutput = false
        }
    }

    fun editLayerTopology(
        layer: ProLayer,
        amend: (ProDocument, ProLayerTree, String) -> ProLayerTree?
    ) {
        if (!ownsDocumentDeck() || grouping != null || activeGroupId != null ||
            latestDocument.layers.getOrNull(selected) !== layer) return
        cancelGesture()
        val identified = editableHierarchy(document)
        val layout = requireNotNull(identified.layerTree)
        val id = requireNotNull(identified.layers[selected].layerId)
        val next = amend(identified, layout, id) ?: return
        if (next != layout) commit(identified.withLayerTree(next))
    }

    fun reparentOwnedLayer(move: ProLayerParentMove) {
        if (section != ProSection.LAYERS || showLayerProperties || !ownsDocumentDeck() ||
            grouping != null || activeGroupId != null || groupOpacityEdit != null ||
            latestDocument.layers.getOrNull(selected)?.layerId != move.layerId ||
            move !in latestDocument.layerParentMoves(move.layerId)) return
        val next = latestDocument.layerTree?.reparentLayer(move) ?: return
        if (cancelGesture()) return
        if (commit(latestDocument.withLayerTree(next))) finishedOutput = false
    }

    fun ownsMaskPlacement(owner: ProLayerEditOwner, mask: ProPaintedMask): Boolean =
        ownsDocumentDeck() && section == ProSection.MASK && maskTarget == ProEditableMaskTarget.MASK &&
            ownsLayerEdit(owner) && owner.layer.paintedMask === mask && maskStroke == null

    fun moveFixedMask(owner: ProLayerEditOwner, mask: ProPaintedMask, x: Float, y: Float) {
        if (!ownsMaskPlacement(owner, mask)) return
        val changed = mask.withFixedPosition(owner.layer, owner.document.canvasAspectRatio, x, y) ?: return
        if (changed != mask && commit(withEditedLayer(owner, owner.layer.copy(paintedMask = changed)))) {
            notice = "Mask position applied."
        }
    }

    val frozenMaskLinkNotice = "Restore the photo’s position and perspective to link this mask."

    fun changeMaskAttachment(owner: ProLayerEditOwner, mask: ProPaintedMask, linked: Boolean?) {
        if (!ownsMaskPlacement(owner, mask)) return
        val changed = if (linked == null) mask.copy(attachment = null)
            else mask.withPhotoLink(owner.document, owner.layer, linked)
        if (changed == null) {
            notice = if (owner.layer.hasFrozenPaintedPerspective) frozenMaskLinkNotice
                else "This mask position is outside the supported range."
            return
        }
        if (changed != mask && commit(withEditedLayer(owner, owner.layer.copy(paintedMask = changed)))) {
            notice = when (linked) {
                true -> "Mask linked at its current position."
                false -> "Mask fixed on the canvas."
                null -> "Mask placement reset to the photo."
            }
        }
    }

    fun beginEditableMask(layer: ProLayer, linkedSelection: ProCompoundMask? = null) {
        if (!ownsDocumentDeck() || maskPreparation != null || layer.mask != null ||
            layer.paintedMask != null || layer.compoundMask !== linkedSelection || layer.kind != ProLayerKind.IMAGE ||
            !canAddPhotoMask(layer, strokeOnly = linkedSelection == null)) return
        if (linkedSelection != null && (!layer.visible || layer.opacity <= 0f)) return
        if (layer.liquify != null) {
            notice = "Clear this photo’s Liquify strokes before creating a painted mask."
            return
        }
        val owner = layerEditOwner(layer) ?: return
        maskPreparation = owner
        scope.launch {
            try {
                val reference = withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    ProMaskSource.verify(context, layer, layer.boundPhotoSource()) {
                        job.ensureActive()
                    }
                }
                if (maskPreparation !== owner || section != ProSection.MASK || !expanded || !chrome ||
                    !ownsLayerEdit(owner)) return@launch
                if (layer.sourceSize != null && layer.sourceSize != reference.size) {
                    notice = "This source photo changed. Replace the image before creating a mask."
                    return@launch
                }
                val identified = if (layer.layerId == null) layer.withNewLayerId() else layer
                val bound = when {
                    linkedSelection != null -> identified
                    identified.nativePlacementId == null -> ProImageGeometry.recordImport(identified, reference.size)
                    else -> ProImageGeometry.bind(identified, reference.size)
                }
                val painted = ProPaintedMask(java.util.UUID.randomUUID().toString(),
                    requireNotNull(bound.layerId), requireNotNull(bound.nativePlacementId), reference,
                    linkedSelection = linkedSelection)
                val next = withEditedLayer(owner, bound.copy(compoundMask = null, paintedMask = painted))
                if (!ProMath.valid(next)) {
                    if (linkedSelection != null) notice = "The linked mask could not be prepared for painting."
                    return@launch
                }
                if (commit(next)) {
                    maskTarget = ProEditableMaskTarget.MASK
                    maskView = ProEditableMaskView.COMPOSITE
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (maskPreparation === owner && ownsLayerEdit(owner)) {
                    notice = error.message ?: "The photo could not be prepared for masking."
                }
            } finally {
                if (maskPreparation === owner) maskPreparation = null
            }
        }
    }

    fun selectedEffectOn(layer: ProLayer): ProEffectInstance? {
        val instances = layer.effectStack?.effects.orEmpty()
        return instances.firstOrNull { it.id == selectedOrderedEffect } ?: instances.firstOrNull()
    }

    fun ownsEffectMaskEditor(editor: ProEffectMaskEditor, layer: ProLayer): Boolean =
        effectMaskEditor === editor && section == ProSection.PIXEL && showOrderedEffects &&
            editor.workId == saveTarget.workId && editor.sourceRevision == sourceRevision &&
            editor.layerId == layer.layerId && selectedEffectOn(layer)?.let {
                it.id == editor.effectId && it.paintedMask?.id == editor.maskId
            } == true

    fun ownsEffectMaskDeck(editor: ProEffectMaskEditor, layer: ProLayer): Boolean =
        colorRangeRefinementReview == null && effectMaskBaseEdit == null &&
            ownsDocumentDeck() && ownsEffectMaskEditor(editor, layer)

    fun ownsColorRangeRefinement(review: ProColorRangeRefinementReview): Boolean {
        if (colorRangeRefinementReview !== review || !chrome || !expanded || !ownsLayerEdit(review.owner)) return false
        return when (val target = review.target) {
            is ProColorRangeRefinementTarget.Photo -> section == ProSection.MASK &&
                maskTarget == ProEditableMaskTarget.MASK && maskView == ProEditableMaskView.COMPOSITE
            is ProColorRangeRefinementTarget.Filter -> !finishedOutput &&
                ownsEffectMaskEditor(target.editor, review.owner.layer) &&
                selectedEffectOn(review.owner.layer) === target.effect &&
                effectMaskStroke == null && effectMaskRangeCopy == null
        }
    }

    fun filterRefinementDeckAvailable(): Boolean =
        !showFile && !showHelp && !showProjects && !showSave && !showExport && !showExportRecovery && !confirmDelete

    fun flipFilterPhoto(layer: ProLayer) {
        if (!ownsDocumentDeck() || section != ProSection.MOVE || !filterRefinementDeckAvailable() ||
            finishedOutput || preciseTarget != null || advancedTransformOwner != null || layerEditDraft != null ||
            !layer.visible || layer.opacity <= 0f) return
        val owner = layerEditOwner(layer) ?: return
        if (!layer.canFlipFilterPhoto(owner.document.canvasAspectRatio)) return
        val flipped = layer.copy(edits = layer.edits.copy(mirrored = !layer.edits.mirrored))
        if (commit(withEditedLayer(owner, flipped))) notice = "Photo flipped horizontally."
        else notice = "This photo’s current edits cannot be kept through a horizontal flip."
    }

    fun ownsEffectMaskBaseEdit(edit: ProEffectMaskBaseEdit): Boolean =
        effectMaskBaseEdit === edit && !finishedOutput && ownsDocumentDeck() && filterRefinementDeckAvailable() &&
            ownsLayerEdit(edit.owner) && ownsEffectMaskEditor(edit.editor, edit.owner.layer) &&
            selectedEffectOn(edit.owner.layer) === edit.effect && edit.effect.paintedMask === edit.mask &&
            effectMaskStroke == null && effectMaskRangeCopy == null && layerEditDraft == null &&
            colorRangeRefinementReview == null

    fun openEffectMaskBasePosition(editor: ProEffectMaskEditor, layer: ProLayer, effect: ProEffectInstance) {
        if (!ownsEffectMaskDeck(editor, layer) || !filterRefinementDeckAvailable() || finishedOutput ||
            selectedEffectOn(layer) !== effect || effect.isSpatial || !layer.visible || layer.opacity <= 0f ||
            effectMaskStroke != null || effectMaskRangeCopy != null || layerEditDraft != null) return
        val mask = effect.paintedMask?.takeIf { it.belongsTo(layer, effect) } ?: return
        val range = mask.refinedRange ?: return
        val owner = layerEditOwner(layer) ?: return
        if (!supportsFixedEffectMaskBase(layer, owner.document.canvasAspectRatio)) {
            notice = "A fixed filter base supports an uncropped photo and a horizontal flip. Reset other image geometry first."
            return
        }
        effectMaskBaseEdit = ProEffectMaskBaseEdit(editor, owner, effect, mask, range)
    }

    fun finishEffectMaskBasePosition(edit: ProEffectMaskBaseEdit, range: ProEffectMaskRange) {
        if (!ownsEffectMaskBaseEdit(edit)) return
        val layer = edit.owner.layer
        val effect = edit.effect.copy(paintedMask = edit.mask.copy(refinedRange = range))
        val stack = layer.effectStack?.replace(effect) ?: return
        effectMaskBaseEdit = null
        if (range != edit.range && commit(withEditedLayer(edit.owner, layer.copy(effectStack = stack)))) {
            notice = when (range.fixedAttachment?.linked) {
                true -> "Filter mask base linked without moving."
                false -> "Filter mask base fixed on the artboard."
                null -> "Filter mask base linked to the photo."
            }
        }
    }

    val shownEffectMaskBaseEdit = visibleProEffectMaskBaseEdit(effectMaskInteraction, ::ownsEffectMaskBaseEdit)

    fun canActOnColorRangeRefinement(review: ProColorRangeRefinementReview): Boolean =
        ownsColorRangeRefinement(review) &&
            (review.target !is ProColorRangeRefinementTarget.Filter || filterRefinementDeckAvailable())

    fun beginColorRangeRefinement(owner: ProLayerEditOwner, target: ProColorRangeRefinementTarget) {
        val draft = ProLayerEditDraft(owner, owner.layer)
        colorRangeRefinementReview = ProColorRangeRefinementReview(owner, target, draft)
        layerEditDraft = draft
    }

    fun openColorRangeRefinement(layer: ProLayer) {
        if (!ownsDocumentDeck() || section != ProSection.MASK || maskTarget != ProEditableMaskTarget.MASK ||
            colorRangeRefinementReview != null || maskCorrectionReview != null || maskStroke != null ||
            layerEditDraft != null || !layer.visible || layer.opacity <= 0f) return
        val mask = layer.paintedMask?.takeIf {
            it.enabled && it.colorRange?.size?.let { size -> ProColorRangeRefinement.supports(size) } == true
        } ?: return
        val owner = layerEditOwner(layer) ?: return
        beginColorRangeRefinement(owner, ProColorRangeRefinementTarget.Photo(mask, maskView))
        maskView = ProEditableMaskView.COMPOSITE
    }

    fun openEffectMaskRangeRefinement(editor: ProEffectMaskEditor, layer: ProLayer, effect: ProEffectInstance) {
        if (!filterRefinementDeckAvailable() || !ownsEffectMaskDeck(editor, layer) ||
            selectedEffectOn(layer) !== effect || !effect.acceptsRefinedMaskRange ||
            !layer.visible || layer.opacity <= 0f || effectMaskStroke != null ||
            effectMaskRangeCopy != null || layerEditDraft != null) return
        val mask = effect.paintedMask?.takeIf { it.belongsTo(layer, effect) } ?: return
        val range = mask.refinedRange?.takeIf { ProColorRangeRefinement.supports(it.selection.size) } ?: return
        val owner = layerEditOwner(layer) ?: return
        beginColorRangeRefinement(owner, ProColorRangeRefinementTarget.Filter(editor, effect, mask, range))
    }

    fun stageColorRangeRefinement(review: ProColorRangeRefinementReview, spec: ProColorRangeRefinement?) {
        if (!ownsDocumentDeck() || !canActOnColorRangeRefinement(review) || colorRangeRefinementApply != null ||
            layerEditDraft !== review.draft.takeIf { review.after }) return
        if (review.spec == spec && review.after) return
        val layer = review.target.replace(review.owner.layer, spec) ?: return
        val draft = ProLayerEditDraft(review.owner, layer)
        layerEditDraft = draft
        colorRangeRefinementReview = review.copy(draft = draft, spec = spec, after = true, error = null)
    }

    fun compareColorRangeRefinement(review: ProColorRangeRefinementReview, after: Boolean) {
        if (!ownsDocumentDeck() || !canActOnColorRangeRefinement(review) || colorRangeRefinementApply != null ||
            review.after == after || layerEditDraft !== review.draft.takeIf { review.after }) return
        layerEditDraft = review.draft.takeIf { after }
        colorRangeRefinementReview = review.copy(after = after)
    }

    fun confirmColorRangeRefinement(review: ProColorRangeRefinementReview) {
        if (ownsDocumentDeck() && canActOnColorRangeRefinement(review) && colorRangeRefinementApply == null &&
            review.after && review.changed && layerEditDraft === review.draft && layerEditFrame?.draft === review.draft) {
            colorRangeRefinementApply = review
        }
    }

    val shownColorRangeRefinement = colorRangeRefinementReview?.takeIf(::ownsColorRangeRefinement)
    LaunchedEffect(colorRangeRefinementReview, shownColorRangeRefinement, contentRevision) {
        val review = colorRangeRefinementReview
        if (review != null && !ownsColorRangeRefinement(review)) closeColorRangeRefinement()
    }
    LaunchedEffect(colorRangeRefinementApply) {
        val review = colorRangeRefinementApply ?: return@LaunchedEffect
        try {
            withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                ProMaskSource.verify(context, review.owner.layer, review.target.source) {
                    job.ensureActive()
                }
            }
            val frame = layerEditFrame
            if (colorRangeRefinementApply === review && canActOnColorRangeRefinement(review) && review.after &&
                layerEditDraft === review.draft && frame?.draft === review.draft &&
                commit(withEditedLayer(review.owner, review.draft.layer))) {
                preview = frame.bitmap
                closeColorRangeRefinement()
                notice = when {
                    review.target is ProColorRangeRefinementTarget.Filter -> "Effect range refined."
                    review.spec == null -> "Color range refinement cleared."
                    else -> "Color range refined."
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (colorRangeRefinementApply === review && ownsColorRangeRefinement(review)) {
                colorRangeRefinementReview = review.copy(error = "Could not verify the original photo. The mask was kept.")
            }
        } finally {
            if (colorRangeRefinementApply === review) colorRangeRefinementApply = null
        }
    }

    fun ownsMaskCorrectionReview(review: ProMaskCorrectionReview): Boolean =
        maskCorrectionReview === review && section == ProSection.MASK && chrome && expanded &&
            maskTarget == ProEditableMaskTarget.MASK && maskView == ProEditableMaskView.COMPOSITE &&
            ownsLayerEdit(review.owner)

    fun openMaskCorrectionReview(layer: ProLayer) {
        if (!ownsDocumentDeck() || section != ProSection.MASK || !chrome || !expanded ||
            maskTarget != ProEditableMaskTarget.MASK || maskCorrectionReview != null ||
            maskStroke != null || layerEditDraft != null || !layer.visible || layer.opacity <= 0f) return
        val mask = layer.paintedMask?.takeIf { it.enabled && it.coverage.strokes.isNotEmpty() } ?: return
        val owner = layerEditOwner(layer) ?: return
        maskCorrectionReview = ProMaskCorrectionReview(owner, mask, maskView)
        maskView = ProEditableMaskView.COMPOSITE
    }

    fun chooseMaskCorrection(review: ProMaskCorrectionReview, index: Int, stroke: ProMaskStroke) {
        if (!ownsDocumentDeck() || !ownsMaskCorrectionReview(review) || review.index != null ||
            maskCorrectionApply != null || layerEditDraft != null) return
        val reduced = review.mask.removeCorrection(index, stroke) ?: return
        val draft = ProLayerEditDraft(review.owner, review.owner.layer.copy(paintedMask = reduced))
        layerEditDraft = draft
        maskCorrectionReview = review.copy(index = index, draft = draft, after = true, issue = null)
    }

    fun compareMaskCorrection(review: ProMaskCorrectionReview, after: Boolean) {
        if (!ownsDocumentDeck() || !ownsMaskCorrectionReview(review) || maskCorrectionApply != null ||
            review.draft == null || review.after == after || layerEditDraft !== review.draft.takeIf { review.after }) return
        layerEditDraft = review.draft.takeIf { after }
        maskCorrectionReview = review.copy(after = after)
    }

    fun returnToMaskCorrections(review: ProMaskCorrectionReview, issue: String? = null) {
        if (maskCorrectionReview !== review) return
        maskCorrectionApply = null
        if (layerEditDraft === review.draft) layerEditDraft = null
        maskCorrectionReview = review.copy(index = null, draft = null, after = false, issue = issue)
    }

    fun confirmMaskCorrection(review: ProMaskCorrectionReview) {
        val draft = review.draft ?: return
        if (ownsDocumentDeck() && ownsMaskCorrectionReview(review) && review.after && maskCorrectionApply == null &&
            layerEditDraft === draft && layerEditFrame?.draft === draft) {
            maskCorrectionApply = ProMaskCorrectionApply(review)
        }
    }

    val composingMaskCorrectionReview = maskCorrectionReview?.takeIf(::ownsMaskCorrectionReview)
    LaunchedEffect(maskCorrectionReview, composingMaskCorrectionReview) {
        val review = maskCorrectionReview
        if (review != null && !ownsMaskCorrectionReview(review)) closeMaskCorrectionReview()
    }
    LaunchedEffect(maskCorrectionApply) {
        val request = maskCorrectionApply ?: return@LaunchedEffect
        val review = request.review
        val draft = review.draft ?: return@LaunchedEffect
        try {
            withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                ProMaskSource.verify(context, review.owner.layer, review.mask.source) {
                    job.ensureActive()
                }
            }
            val frame = layerEditFrame
            if (maskCorrectionApply === request && ownsMaskCorrectionReview(review) && review.after &&
                layerEditDraft === draft && frame?.draft === draft &&
                commit(withEditedLayer(review.owner, draft.layer))) {
                preview = frame.bitmap
                closeMaskCorrectionReview()
                notice = "Mask correction removed."
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            if (maskCorrectionApply === request && ownsMaskCorrectionReview(review)) {
                returnToMaskCorrections(review, "Not enough memory to verify the photo. The mask correction was kept.")
            }
        } catch (_: Exception) {
            if (maskCorrectionApply === request && ownsMaskCorrectionReview(review)) {
                returnToMaskCorrections(review, "Could not verify the original photo. The mask correction was kept.")
            }
        } finally {
            if (maskCorrectionApply === request) maskCorrectionApply = null
        }
    }

    fun finishMaskStroke(cancel: Boolean) {
        val stroke = maskStroke ?: return
        maskStroke = null
        val draft = layerEditDraft?.takeIf { it.owner === stroke.owner } ?: return
        finishLayerEdit(draft, cancel || section != ProSection.MASK || maskTarget != ProEditableMaskTarget.MASK)
    }

    fun publishMaskStroke(draft: ProMaskStrokeDraft) {
        if (!ownsLayerEdit(draft.owner) || section != ProSection.MASK ||
            maskTarget != ProEditableMaskTarget.MASK) return
        val brush = draft.brush
        val pressure = draft.pressureSamples?.takeUnless { it.all { sample -> sample == 255 } }
        if (pressure?.all { it == 0 } == true) return
        val stroke = ProMaskStroke(draft.points, brush.radius, brush.coverage, brush.hardness,
            brush.opacityPercent, pressure, flowPercent = brush.flowPercent)
        val reserve = stroke.reservedDabs(draft.mask.source.size)
        if (reserve > 0 && (reserve > ProMaskPressureReplay.MAX_DABS ||
                ProMath.maskDabCount(draft.owner.document) + reserve > ProMaskPressureReplay.MAX_DOCUMENT_DABS)) {
            finishMaskStroke(cancel = true)
            notice = if (brush.flowPercent != null) "This stroke exceeds the mask brush limit. Try a shorter stroke."
                else "This pen stroke exceeds the mask pressure budget. Try a shorter stroke."
            return
        }
        val painted = draft.mask.copy(coverage = ProMaskCoverage(draft.mask.coverage.strokes + stroke))
        layerEditDraft = ProLayerEditDraft(draft.owner, draft.owner.layer.copy(paintedMask = painted))
    }

    fun beginMaskStroke(layer: ProLayer?, point: BrushPoint, width: Int, height: Int, input: ProBrushInput): Boolean {
        if (composedSection != ProSection.MASK || section != composedSection ||
            composedMaskTarget != ProEditableMaskTarget.MASK || maskTarget != composedMaskTarget ||
            maskStroke != null || maskCorrectionReview != null || colorRangeRefinementReview != null ||
            layerEditDraft != null || layer == null || !layer.visible || layer.opacity == 0f) return false
        val mask = layer.paintedMask?.takeIf { it.enabled } ?: return false
        val owner = layerEditOwner(layer) ?: return false
        if (mask.coverage.strokes.size >= ProMaskCoverage.MAX_STROKES ||
            mask.coverage.strokes.sumOf { it.points.size } >= ProMaskCoverage.MAX_POINTS ||
            ProMath.paintedPointCount(owner.document) >= ProMath.MAX_PAINTED_POINTS) {
            notice = "This mask is full. Undo a stroke before painting again."
            return false
        }
        val projection = ProRaster.maskPreviewProjection(layer, width, height, usePhotoMaskPlacement = true)
        val sample = projection.pointAt(point.x * width, point.y * height) ?: return false
        val pressure = input.maskPenPressure?.takeIf { maskBrush.penPressure }?.let { listOf(it) }
        val next = ProMaskStrokeDraft(owner, mask, maskBrush, projection, width, height, listOf(sample), pressure)
        maskStroke = next
        publishMaskStroke(next)
        return true
    }

    fun extendMaskStroke(point: BrushPoint, input: ProBrushInput) {
        val draft = maskStroke ?: return
        if (!ownsLayerEdit(draft.owner) || section != ProSection.MASK) {
            finishMaskStroke(cancel = true)
            return
        }
        val sample = draft.projection.pointAt(point.x * draft.width, point.y * draft.height) ?: return
        val pressure = draft.pressureSamples?.let { input.maskPenPressure ?: it.last() }
        if (sample == draft.points.last() && pressure == draft.pressureSamples?.last()) return
        val points = draft.points + sample
        val used = draft.mask.coverage.strokes.sumOf { it.points.size }
        if (points.size > ProMaskCoverage.MAX_POINTS_PER_STROKE || used + points.size > ProMaskCoverage.MAX_POINTS ||
            ProMath.paintedPointCount(draft.owner.document) + points.size > ProMath.MAX_PAINTED_POINTS) {
            finishMaskStroke(cancel = true)
            notice = "The stroke exceeded this mask’s capacity. Try a shorter stroke."
            return
        }
        val pressures = draft.pressureSamples?.let { it + requireNotNull(pressure) }
        val next = draft.copy(points = points, pressureSamples = pressures)
        maskStroke = next
        publishMaskStroke(next)
    }

    fun openEffectMask(layer: ProLayer, effectId: String) {
        if (effectMaskRequest != null || layer.kind != ProLayerKind.IMAGE ||
            layer.sourceSize == null || layer.nativePlacementId == null || !canAddPhotoMask(layer)) return
        if (layer.liquify != null) {
            notice = "Clear this photo’s Liquify strokes before adding an effect mask."
            return
        }
        val owner = layerEditOwner(layer) ?: return
        val effect = selectedEffectOn(owner.layer)?.takeIf { it.id == effectId } ?: return
        val mask = effect.paintedMask
        if (mask != null) {
            effectMaskEditor = ProEffectMaskEditor(mask.layerId, saveTarget.workId, sourceRevision, effectId, mask.id)
        } else {
            effectMaskRequest = ProEffectMaskRequest(owner, effectId)
            notice = "Checking the original photo for this effect mask…"
        }
    }

    LaunchedEffect(effectMaskRequest) {
        val pending = effectMaskRequest ?: return@LaunchedEffect
        val owner = pending.owner
        val layer = owner.layer
        try {
            val source = withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                ProMaskSource.verify(context, layer, layer.boundPhotoSource()) {
                    job.ensureActive()
                }
            }
            if (effectMaskRequest !== pending || !ownsLayerEdit(owner) || section != ProSection.PIXEL ||
                !showOrderedEffects || source.size != layer.sourceSize) return@LaunchedEffect
            val effect = selectedEffectOn(layer)?.takeIf { it.id == pending.effectId && it.paintedMask == null }
                ?: return@LaunchedEffect
            val mask = ProPaintedEffectMask(java.util.UUID.randomUUID().toString(), effect.id,
                requireNotNull(layer.layerId), requireNotNull(layer.nativePlacementId), source)
            val stack = requireNotNull(layer.effectStack)
            val next = stack.replace(effect.copy(maskId = mask.id, paintedMask = mask)) ?: return@LaunchedEffect
            if (commit(withEditedLayer(owner, layer.copy(effectStack = next)))) {
                effectMaskEditor = ProEffectMaskEditor(mask.layerId, saveTarget.workId, sourceRevision, effect.id, mask.id)
                notice = "Effect mask added."
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (effectMaskRequest === pending) notice = "Could not verify the original photo for this effect mask."
        } finally {
            if (effectMaskRequest === pending) effectMaskRequest = null
        }
    }

    fun effectMaskRangeToCopy(layer: ProLayer, effect: ProEffectInstance): ProEffectMaskRange? {
        if (!effect.acceptsRefinedMaskRange) return null
        val mask = effect.paintedMask?.takeIf { it.belongsTo(layer, effect) } ?: return null
        val photoMask = layer.paintedMask?.takeIf {
            it.layerId == mask.layerId && it.placementId == mask.placementId && it.source == mask.source
        } ?: return null
        val range = photoMask.colorRange ?: return null
        val refinement = photoMask.colorRangeRefinement ?: return null
        val updated = mask.refinedRange?.copy(selection = range, refinement = refinement)
            ?: ProEffectMaskRange(range, refinement)
        return updated.takeUnless { it == mask.refinedRange }
    }

    fun copyEffectMaskRange(editor: ProEffectMaskEditor, layer: ProLayer) {
        if (!ownsEffectMaskDeck(editor, layer) || effectMaskRangeCopy != null || effectMaskStroke != null) return
        val owner = layerEditOwner(layer) ?: return
        val effect = selectedEffectOn(layer) ?: return
        val range = effectMaskRangeToCopy(layer, effect) ?: return
        val changed = requireNotNull(effect.paintedMask).copy(refinedRange = range)
        effectMaskRangeCopy = ProEffectMaskRangeCopy(editor, owner, effect, changed)
    }

    fun ownsEffectMaskRangeCopy(request: ProEffectMaskRangeCopy): Boolean =
        effectMaskRangeCopy === request && chrome && expanded && !finishedOutput &&
            ownsLayerEdit(request.owner) && ownsEffectMaskEditor(request.editor, request.owner.layer) &&
            selectedEffectOn(request.owner.layer) === request.effect && effectMaskStroke == null

    LaunchedEffect(effectMaskRangeCopy) {
        val request = effectMaskRangeCopy ?: return@LaunchedEffect
        val owner = request.owner
        val layer = owner.layer
        try {
            withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                ProMaskSource.verify(context, layer, request.mask.source) {
                    job.ensureActive()
                }
            }
            if (!ownsEffectMaskRangeCopy(request)) return@LaunchedEffect
            val stack = requireNotNull(layer.effectStack)
            val next = stack.replace(request.effect.copy(paintedMask = request.mask)) ?: return@LaunchedEffect
            notice = if (commit(withEditedLayer(owner, layer.copy(effectStack = next)))) {
                "Refined photo range copied to this effect mask."
            } else "This project cannot store another Color range mask."
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (ownsEffectMaskRangeCopy(request)) {
                notice = "The original photo could not be verified. The effect mask was kept."
            }
        } finally {
            if (effectMaskRangeCopy === request) effectMaskRangeCopy = null
        }
    }

    fun setEffectMaskEnabled(editor: ProEffectMaskEditor, layer: ProLayer, enabled: Boolean) {
        if (!ownsEffectMaskDeck(editor, layer) || !filterRefinementDeckAvailable() ||
            effectMaskStroke != null || effectMaskRangeCopy != null || finishedOutput) return
        val owner = layerEditOwner(layer) ?: return
        val effect = selectedEffectOn(layer) ?: return
        val mask = effect.paintedMask ?: return
        if (mask.enabled == enabled) return
        val next = layer.effectStack?.replace(effect.copy(paintedMask = mask.copy(enabled = enabled))) ?: return
        if (commit(withEditedLayer(owner, layer.copy(effectStack = next)))) {
            notice = if (enabled) "Effect mask restored." else "Effect mask disabled."
        }
    }

    fun removeEffectMask(editor: ProEffectMaskEditor, layer: ProLayer) {
        if (!ownsEffectMaskDeck(editor, layer)) return
        val owner = layerEditOwner(layer) ?: return
        val effect = selectedEffectOn(layer) ?: return
        val stack = requireNotNull(layer.effectStack)
        val next = stack.replace(effect.copy(maskId = null, paintedMask = null)) ?: return
        if (commit(withEditedLayer(owner, layer.copy(effectStack = next)))) {
            closeEffectMask()
            notice = "Effect mask removed."
        }
    }

    fun beginEffectMaskStroke(
        layer: ProLayer?, point: BrushPoint, width: Int, height: Int, input: ProBrushInput
    ): Boolean {
        val editor = effectMaskEditor ?: return false
        if (colorRangeRefinementReview != null || effectMaskRangeCopy != null || effectMaskStroke != null ||
            layer == null || !layer.visible || layer.opacity <= 0f || !ownsEffectMaskEditor(editor, layer)) return false
        val owner = layerEditOwner(layer) ?: return false
        val mask = selectedEffectOn(layer)?.paintedMask ?: return false
        if (!mask.enabled) return false
        if (mask.coverage.strokes.size >= ProMaskCoverage.MAX_STROKES ||
            mask.coverage.strokes.sumOf { it.points.size } >= ProMaskCoverage.MAX_POINTS ||
            ProMath.paintedPointCount(owner.document) >= ProMath.MAX_PAINTED_POINTS) {
            notice = "This effect mask is full. Undo a stroke before painting again."
            return false
        }
        val projection = ProRaster.maskPreviewProjection(layer, width, height)
        val sample = projection.pointAt(point.x * width, point.y * height) ?: return false
        val pressure = input.maskPenPressure?.takeIf { effectMaskBrush.penPressure }?.let { listOf(it) }
        effectMaskStroke = ProEffectMaskStroke(editor, owner, effectMaskBrush, projection, width, height,
            listOf(sample), pressure)
        return true
    }

    fun extendEffectMaskStroke(point: BrushPoint, input: ProBrushInput) {
        val draft = effectMaskStroke ?: return
        val layer = draft.owner.layer
        if (!ownsLayerEdit(draft.owner) || !ownsEffectMaskEditor(draft.editor, layer)) {
            effectMaskStroke = null
            return
        }
        val sample = draft.projection.pointAt(point.x * draft.width, point.y * draft.height) ?: return
        val pressure = draft.pressureSamples?.let { input.maskPenPressure ?: it.last() }
        if (sample == draft.points.last() && pressure == draft.pressureSamples?.last()) return
        val points = draft.points + sample
        val mask = selectedEffectOn(layer)?.paintedMask ?: return
        val used = mask.coverage.strokes.sumOf { it.points.size }
        if (points.size > ProMaskCoverage.MAX_POINTS_PER_STROKE || used + points.size > ProMaskCoverage.MAX_POINTS ||
            ProMath.paintedPointCount(draft.owner.document) + points.size > ProMath.MAX_PAINTED_POINTS) {
            effectMaskStroke = null
            notice = "The stroke exceeded this effect mask’s capacity. Try a shorter stroke."
            return
        }
        val pressures = draft.pressureSamples?.let { it + requireNotNull(pressure) }
        effectMaskStroke = draft.copy(points = points, pressureSamples = pressures)
    }

    fun finishEffectMaskStroke(cancel: Boolean) {
        val draft = effectMaskStroke ?: return
        effectMaskStroke = null
        val layer = draft.owner.layer
        if (cancel || !ownsLayerEdit(draft.owner) || !ownsEffectMaskEditor(draft.editor, layer)) return
        val effect = selectedEffectOn(layer) ?: return
        val mask = effect.paintedMask ?: return
        val brush = draft.brush
        val pressure = draft.pressureSamples?.takeUnless { it.all { sample -> sample == 255 } }
        if (pressure?.all { it == 0 } == true) return
        val stroke = ProMaskStroke(draft.points, brush.radius, brush.coverage, brush.hardness,
            opacityPercent = brush.opacityPercent, pressureSamples = pressure, flowPercent = brush.flowPercent)
        val reserve = stroke.reservedDabs(mask.source.size)
        if (reserve > 0 && (reserve > ProMaskPressureReplay.MAX_DABS ||
                ProMath.maskDabCount(draft.owner.document) + reserve > ProMaskPressureReplay.MAX_DOCUMENT_DABS)) {
            notice = if (brush.flowPercent != null) "This stroke exceeds the mask brush limit. Try a shorter stroke."
                else "This pen stroke exceeds the mask pressure budget. Try a shorter stroke."
            return
        }
        val changed = mask.copy(coverage = ProMaskCoverage(mask.coverage.strokes + stroke))
        val stack = requireNotNull(layer.effectStack)
        val next = stack.replace(effect.copy(paintedMask = changed)) ?: return
        if (commit(withEditedLayer(draft.owner, layer.copy(effectStack = next)))) {
            notice = "Effect mask stroke applied."
        }
    }

    fun openLayerCreation() {
        if (!canEditDocument() || document.layers.size >= ProMath.MAX_LAYERS) return
        showArrangement = false
        grouping = null
        activeGroupId = null
        cancelGesture()
        selectTool(ProSection.LAYERS)
        showLayerProperties = false
        showAdd = true
    }

    fun openLayerProperties() {
        if (!canEditDocument() || activeGroupId != null || grouping != null || !canEditLayer(selected)) return
        cancelGesture()
        selectTool(ProSection.LAYERS)
        showAdd = false
        showLayerProperties = true
        finishedOutput = false
    }

    fun restoreHistory(undo: Boolean) {
        if (cancelGesture()) return
        val current = historyEntry(latestDocument)
        val (restored, nextHistory) = (if (undo) history.undo(current) else history.redo(current))
            ?: return
        val keepUnselected = selected < 0 && activeGroupId == null &&
            restored.saveTarget.workId == current.saveTarget.workId &&
            restored.saveTarget.nativeOwnerId == current.saveTarget.nativeOwnerId
        clearToolDrafts()
        history = nextHistory
        resetDocument = restored.resetDocument
        saveTarget = restored.saveTarget
        selected = if (keepUnselected) -1 else restored.selectionAfter(current)
        entryDocument = baselines[saveTarget.workId]?.entryDocument ?: restored.document
        publishDocument(restored.document)
    }

    fun hasUnresolvedToolDraft(): Boolean {
        if (effectMaskBaseEdit != null) {
            notice = "Apply or cancel the filter mask base position first."
            return true
        }
        if (colorRangeRefinementReview?.changed == true) {
            notice = "Apply or cancel the current Color range refinement first."
            return true
        }
        if (localTone.draft != null || localTone.working) {
            notice = if (localTone.draft?.layer?.localTone?.hasSpatialStroke == true ||
                localTone.draft?.owner?.layer?.localTone?.hasSpatialStroke == true) {
                "Apply or cancel the current local adjustment first."
            } else "Apply or cancel the current Dodge & burn draft first."
            return true
        }
        if (liquifyState.retextureEdit?.changed == true || liquifyState.retextureApplying != null) {
            notice = "Apply or cancel the current texture edits first."
            return true
        }
        if (arrangementRequest != null) {
            notice = "Wait for the selected items to finish arranging."
            return true
        }
        val detail = subjectOpacityEdit
        val priorMatte = detail?.owner?.layer?.paintedMask?.subject
        if (detail != null && (detail.settings != priorMatte?.opacity || detail.refinement != priorMatte?.refinement)) {
            notice = if (detail.refining) "Apply or cancel the current matte refinement first."
                else "Apply or cancel the current detail draft first."
            return true
        }
        val defringe = subjectDefringe
        if (defringe != null && defringe.settings != defringe.owner.layer.paintedMask?.subject?.defringe) {
            notice = "Apply or cancel the current defringe draft first."
            return true
        }
        val colorRange = colorRangeOwner
        val original = colorRange?.layer?.paintedMask?.colorRange
        if (colorRange != null && colorRangePicks.isNotEmpty() &&
            (original?.picks != colorRangePicks || original?.settings != colorRangeSettings)) {
            notice = "Apply or close the current Color range draft first."
            return true
        }
        if (hasUnappliedSubjectGuides()) {
            notice = "Apply the cutout or clear its guides before leaving Photo Pro."
            return true
        }
        if (activeStroke != null || selectionStart != null) {
            notice = "Finish the current Pro gesture before leaving."
            return true
        }
        if (polygonSelection != null) {
            notice = "Finish or cancel the polygon before leaving Photo Pro."
            return true
        }
        if (draftSelection != null || compoundSelection?.operations?.isNotEmpty() == true) {
            notice = "Apply or clear the current selection before leaving Photo Pro."
            return true
        }
        if (retouchSource != null || retouchSourceImage != null) {
            notice = "Finish or clear the current clone source before leaving Photo Pro."
            return true
        }
        return false
    }

    fun operationToken() = WorkspaceOperationToken(
        ownerId = "$ownerId:${saveTarget.workId}:$sourceRevision",
        contentRevision = contentRevision
    )
    fun owns(token: WorkspaceOperationToken): Boolean =
        token.ownerId == "$ownerId:${saveTarget.workId}:$sourceRevision" &&
            token.contentRevision == contentRevision

    fun ownsCapture(token: WorkspaceOperationToken, captured: ProDocument, snapshot: ProWorkspaceSession): Boolean =
        owns(token) && latestDocument === captured && snapshot.isCheckpointReadyFor(captured) &&
            snapshot.checkpointBinding?.matches(captured, latestSession) == true

    fun cancelDeparture() {
        linkedOriginalsRequest = null
        pendingDeparture = null
        departureStage = ProDepartureStage.PROMPT
    }
    fun closeLayeredImportReview() {
        if (busy) return
        val review = layeredImportReview ?: return
        layeredImportReview = null
        if (review is ProLayeredImportReview.Pending) {
            val abandoned = review.take()
            if (pendingDeparture?.token == review.departure.token) cancelDeparture()
            if (abandoned != null) {
                scope.launch(NonCancellable + Dispatchers.IO) { abandoned.discardUnadopted() }
            }
            notice = "Import canceled. Current work kept."
        }
    }

    DisposableEffect(projectDialogs) {
        onDispose {
            // The picker can transfer a review before a frame observes it.
            val pending = projectDialogs.layeredImportReview.value as? ProLayeredImportReview.Pending
            pending?.take()?.let { abandoned ->
                scope.launch(NonCancellable + Dispatchers.IO) { abandoned.discardUnadopted() }
            }
        }
    }

    fun cancelSave() {
        if (busy) return
        showSave = false
        pendingReplace = null
        retrySave = null
        projectDialogs.saveRejectedTarget.value = null
        projectDialogs.saveRejectedReason.value = null
        saveError = null
        cancelDeparture()
    }
    fun requestDeparture(destination: ProDestination) {
        if (busy || exporting || pendingDeparture != null) {
            notice = "Finish the current Pro operation before leaving."
            return
        }
        if (cancelGesture()) {
            notice = "Unfinished gesture canceled. Your completed edits are kept."
            return
        }
        if (hasUnresolvedToolDraft()) return
        val snapshot = readySnapshot() ?: return
        pendingDeparture = ProDepartureRequest(operationToken(), document, snapshot, destination)
        val opensPackage = destination is ProDestination.ImportLayered && destination.format.isNativePortable
        departureStage = if (destination !is ProDestination.RelinkTypedOriginal &&
            (snapshot.isDirty(document) || (opensPackage && linkedDraftDirty))) {
            ProDepartureStage.PROMPT
        } else ProDepartureStage.READY
    }
    fun ownsEffectAction(target: ProEffectActionOwner): Boolean {
        if (!owns(target.token) || target.document !== latestDocument || target.history !== history ||
            latestSession.ownerId != ownerId || latestSession.contentRevision > contentRevision ||
            exporting || pendingDeparture != null) return false
        val hierarchy = target.hierarchy
        val group = target.group
        if (group != null) {
            return section == ProSection.PIXEL && effectMaskEditor == null && grouping == null &&
                activeGroupId == group.id && target.ids.singleOrNull() == group.id &&
                latestDocument.layerTree?.node(group.id) === group
        }
        return if (hierarchy == null) {
            section == ProSection.PIXEL && showOrderedEffects && effectMaskEditor == null && grouping == null &&
                activeGroupId == null && latestDocument.layers.getOrNull(selected)?.layerId == target.ids.singleOrNull()
        } else {
            section == ProSection.LAYERS && grouping === hierarchy && !showArrangement &&
                hierarchy.targets.mapTo(mutableSetOf()) { it.id } == target.ids
        }
    }

    fun actionLibraryOperation(
        state: ProEffectActionState,
        update: () -> ProEffectActionDialogModel
    ) {
        if (busy || effectActionState?.owner !== state.owner || !ownsEffectAction(state.owner)) return
        busy = true
        effectActionState = state.copy(dialog = state.dialog.copy(busy = true, error = null))
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { update() }
                if (effectActionState?.owner === state.owner) {
                    effectActionState = state.copy(dialog = result).takeIf { ownsEffectAction(state.owner) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (effectActionState?.owner === state.owner && ownsEffectAction(state.owner)) {
                    effectActionState = state.copy(dialog = state.dialog.copy(
                        busy = false, error = error.message ?: "Could not update saved actions."
                    ))
                }
            } finally {
                busy = false
            }
        }
    }

    fun openEffectActions(
        ids: Set<String>, hierarchy: ProHierarchySelection? = null, group: ProLayerNode.Group? = null
    ) {
        if (!ownsDocumentDeck() || ids.isEmpty()) return
        if (cancelGesture()) {
            notice = "Unfinished gesture canceled. Open Saved actions again to continue."
            return
        }
        if (hasUnresolvedToolDraft()) return
        val target = ProEffectActionOwner(document, history, operationToken(), ids.toSet(), hierarchy, group)
        if (!ownsEffectAction(target)) return
        val names = ids.map { id ->
            document.layers.firstOrNull { it.layerId == id }?.name ?: group?.takeIf { it.id == id }?.name
                ?: (hierarchy?.editable?.layerTree?.node(id) as? ProLayerNode.Group)?.name ?: "Unidentified layer"
        }
        val capture = if (hierarchy == null) ProEffectActions.capture(document, ids.single()) else null
        val opacityCapture = when {
            group != null -> ProEffectActions.captureGroupOpacity(document, group.id)
            hierarchy == null -> ProEffectActions.capturePhotoOpacity(document, ids.single())
            else -> null
        }
        val blendCapture = if (hierarchy == null && group == null) {
            ProEffectActions.capturePhotoBlend(document, ids.single())
        } else null
        val blendOpacityCapture = if (hierarchy == null && group == null) {
            ProEffectActions.capturePhotoBlendOpacity(document, ids.single())
        } else null
        val appearanceCapture = if (hierarchy == null && group == null) {
            ProEffectActions.capturePhotoAppearance(document, ids.single(), capture)
        } else null
        val visibilityCapture = if (hierarchy == null && group == null) {
            ProEffectActions.capturePhotoVisibility(document, ids.single())
        } else null
        val groupVisibilityCapture = group?.let { ProEffectActions.captureGroupVisibility(document, it.id) }
        val groupAppearanceCapture = group?.let { ProEffectActions.captureGroupAppearance(document, it.id, capture) }
        val groupTargets = group != null || hierarchy?.targets?.all { it is ProHierarchyTarget.Group } == true
        val initial = ProEffectActionDialogModel(
            capture = capture, opacityCapture = opacityCapture, blendCapture = blendCapture,
            appearanceCapture = appearanceCapture, visibilityCapture = visibilityCapture,
            targetNames = names, groupTarget = groupTargets, groupVisibilityCapture = groupVisibilityCapture,
            groupAppearanceCapture = groupAppearanceCapture, blendOpacityCapture = blendOpacityCapture
        )
        val state = ProEffectActionState(target, initial)
        effectActionState = state
        actionLibraryOperation(state) { initial.copy(entries = actionLibrary.read()) }
    }

    fun onEffectActionEvent(event: ProEffectActionEvent, displayedOwner: ProEffectActionOwner? = null) {
        val state = effectActionState ?: return
        if (busy || displayedOwner != null && state.owner !== displayedOwner) return
        val target = state.owner
        val dialog = state.dialog
        fun update(next: ProEffectActionDialogModel) { effectActionState = state.copy(dialog = next) }
        fun ownsRemoval(request: ProActionRemoval): Boolean =
            dialog.removal === request && dialog.saveDraft == null &&
                (dialog.selected as? ProActionLibraryEntry.Available)?.action === request.action

        if (event == ProEffectActionEvent.Back) {
            if (dialog.removal != null || dialog.saveDraft != null) return
            effectActionState = null
            return
        }
        if (event is ProEffectActionEvent.CancelSave) {
            if (dialog.removal == null && dialog.saveDraft?.identity === event.identity) {
                update(dialog.copy(saveDraft = null, error = null))
            }
            return
        }
        if (event is ProEffectActionEvent.CancelRemove) {
            if (ownsRemoval(event.request)) update(dialog.copy(removal = null, error = null))
            return
        }
        if (!ownsEffectAction(target)) {
            update(dialog.copy(error = "The selected layers changed. Reopen Saved actions to review them."))
            return
        }
        when (event) {
            is ProEffectActionEvent.Select -> {
                val entry = dialog.entries.firstOrNull { it.id == event.id } ?: return
                if (dialog.saveDraft != null || dialog.removal != null) return
                val action = (entry as? ProActionLibraryEntry.Available)?.action
                val mode = if (action != null && action.pattern !is ProEffectActionPattern) {
                    ProEffectActionMode.REPLACE
                } else dialog.mode
                update(dialog.copy(selection = entry.id, error = null, mode = mode, preflight = action?.let {
                    ProEffectActions.preflight(target.document, target.ids, it, mode, safeExportSize)
                }))
            }
            is ProEffectActionEvent.SetMode -> {
                val entry = dialog.selected as? ProActionLibraryEntry.Available ?: return
                if (entry.action.pattern !is ProEffectActionPattern || event.mode == dialog.mode ||
                    dialog.saveDraft != null || dialog.removal != null) return
                update(dialog.copy(mode = event.mode, error = null,
                    preflight = ProEffectActions.preflight(target.document, target.ids, entry.action, event.mode, safeExportSize)))
            }
            is ProEffectActionEvent.StartSave -> {
                val capture = (dialog.capture as? ProActionCapture.Ready)?.pattern
                if (dialog.saveDraft != null || dialog.removal != null ||
                    (event.pattern !== capture && event.pattern !== dialog.opacityCapture &&
                        event.pattern !== dialog.blendCapture && event.pattern !== dialog.appearanceCapture &&
                        event.pattern !== dialog.visibilityCapture && event.pattern !== dialog.groupVisibilityCapture &&
                        event.pattern !== dialog.groupAppearanceCapture && event.pattern !== dialog.blendOpacityCapture) ||
                    dialog.entries.size >= ProActionLibrary.MAX_ACTIONS) return
                update(dialog.copy(saveDraft = ProActionSaveDraft(event.pattern), error = null))
            }
            is ProEffectActionEvent.SetName -> {
                val draft = dialog.saveDraft?.takeIf { it.identity === event.identity } ?: return
                update(dialog.copy(saveDraft = draft.copy(name = event.name), error = null))
            }
            is ProEffectActionEvent.Save -> {
                val draft = dialog.saveDraft?.takeIf { it === event.draft } ?: return
                actionLibraryOperation(state) {
                    val action = actionLibrary.save(draft.name, draft.pattern)
                    val entries = (dialog.entries + ProActionLibraryEntry.Available(action))
                        .sortedBy { ProEffectAction.nameKey(it.name) }
                    val mode = if (action.pattern is ProEffectActionPattern) dialog.mode else ProEffectActionMode.REPLACE
                    dialog.copy(entries = entries, selection = action.id, saveDraft = null, error = null, mode = mode,
                        preflight = ProEffectActions.preflight(target.document, target.ids, action, mode, safeExportSize))
                }
            }
            is ProEffectActionEvent.StartRemove -> {
                val selectedAction = (dialog.selected as? ProActionLibraryEntry.Available)?.action
                if (dialog !== event.displayed || selectedAction !== event.action ||
                    dialog.saveDraft != null || dialog.removal != null) return
                update(dialog.copy(removal = ProActionRemoval(event.action), error = null))
            }
            is ProEffectActionEvent.Remove -> {
                val request = event.request
                if (!ownsRemoval(request)) return
                actionLibraryOperation(state) {
                    if (!actionLibrary.delete(request.action)) {
                        throw java.io.IOException("This saved action changed. Reopen the library.")
                    }
                    dialog.copy(entries = dialog.entries.filterNot { it.id == request.action.id }, selection = null,
                        removal = null, preflight = null, error = null)
                }
            }
            is ProEffectActionEvent.Apply -> {
                val plan = event.plan
                if (dialog.busy || dialog.saveDraft != null || dialog.removal != null ||
                    (dialog.preflight as? ProActionPreflight.Ready)?.plan !== plan) return
                when (val result = ProEffectActions.apply(plan, latestDocument)) {
                    ProActionApplication.Unchanged -> Unit
                    is ProActionApplication.Declined -> update(dialog.copy(error = result.message))
                    is ProActionApplication.Applied -> {
                        effectActionState = null
                        if (!commit(result.document)) {
                            update(dialog.copy(error = "Could not commit this saved action."))
                            return
                        }
                        if (plan.action.pattern is ProEffectActionPattern ||
                            plan.action.pattern is ProPhotoAppearanceActionPattern ||
                            plan.action.pattern is ProGroupAppearanceActionPattern) {
                            selectedOrderedEffect = null
                            orderedEffectsEpoch++
                        }
                        val hierarchy = target.hierarchy
                        if (hierarchy != null) grouping = hierarchy.copy(
                            original = result.document, editable = editableHierarchy(result.document)
                        )
                        val targetType = if (plan.action.pattern.scope == ProEffectScope.GROUP_OUTPUT) "group" else "layer"
                        val targetLabel = if (plan.changedCount == 1) targetType else "${targetType}s"
                        notice = target.group?.let { "Action applied to ${it.name}." }
                            ?: "Action applied to ${plan.changedCount} $targetLabel."
                    }
                }
            }
            ProEffectActionEvent.Back, is ProEffectActionEvent.CancelSave, is ProEffectActionEvent.CancelRemove -> Unit
        }
    }

    fun closeLayeredExportReview() {
        val review = layeredExportReview ?: return
        layeredExportReview = null
        packageReviewOwner = null
        layeredReviewFailure = null
        scope.launch { withContext(Dispatchers.IO) { layeredTransfer.discard(review.stage) } }
    }
    fun requestBack() {
        when {
            busy || exporting -> notice = "Wait for the current Pro operation to finish."
            effectActionState != null -> {
                val state = effectActionState ?: return
                val event = state.dialog.removal?.let { ProEffectActionEvent.CancelRemove(it) }
                    ?: state.dialog.saveDraft?.let { ProEffectActionEvent.CancelSave(it.identity) }
                    ?: ProEffectActionEvent.Back
                onEffectActionEvent(event, state.owner)
            }
            subjectOutline != null -> {
                subjectOutline = null
                subjectOutlineResult = null
            }
            layeredExportReview != null -> closeLayeredExportReview()
            layeredImportReview != null -> closeLayeredImportReview()
            pendingReplace != null || showSave -> cancelSave()
            pendingDeparture != null -> cancelDeparture()
            showFile -> showFile = false
            showHelp -> showHelp = false
            showAdd -> showAdd = false
            rename != null -> rename = null
            groupOffset != null -> groupOffset = null
            renameGroup != null -> renameGroup = null
            channelEdit != null -> channelEdit = null
            colorRangeNameEdit != null -> colorRangeNameEdit = null
            insetBevelOpening != null || insetBevelDraft != null -> closeInsetBevel()
            colorRangeRefinementReview?.target is ProColorRangeRefinementTarget.Filter -> closeColorRangeRefinement()
            effectMaskEditor != null || effectMaskRequest != null || groupFilterEditor != null -> closeEffectMask()
            maskCorrectionReview != null -> closeMaskCorrectionReview()
            colorRangeRefinementReview != null -> closeColorRangeRefinement()
            fillReview != null -> if (fillReview?.operation != null) clearFillSelection() else closeFillReview()
            cloneDonorReview != null -> cloneDonorReview?.let(::returnFromCloneDonor)
            liquifyState.retextureEdit != null -> closeRetexture()
            liquifyState.liquifyStrokeReview != null -> closeLiquifyStrokeReview()
            liquifyState.liquifyAreaCapture != null -> {
                liquifyState.liquifyAreaCapture = null
                liquifyState.liquifyMessage = null
            }
            liquifyState.showLiquify -> closeLiquify()
            subjectBackgroundRequest != null -> subjectBackgroundRequest = null
            subjectBackgroundLayerId != null -> subjectBackgroundLayerId = null
            subjectOpacityEdit != null -> {
                cancelSubjectTask()
                subjectOpacityEdit = null
            }
            subjectDefringe != null -> {
                cancelSubjectTask()
                subjectDefringe = null
            }
            showSavedColorRanges -> closeSavedColorRanges()
            colorRangeOwner != null -> closeColorRange()
            showRefinement -> closeRefinement()
            polygonSelection != null -> polygonSelection = null
            showSavedSelections -> showSavedSelections = false
            cloneCapture != null -> cloneCapture?.let(::cancelRepairCapture)
            cloneGesture != null -> {
                val kind = cloneGesture?.kind
                cancelGesture()
                notice = "Unfinished ${kind?.stroke ?: "repair"} stroke canceled."
            }
            localTone.isOpen -> {
                val draft = localTone.draft
                if (draft != null) localTone.cancelDraft(draft) else localTone.close()
            }
            authoredRepairKind != null -> clearCloneTool()
            showArrangement -> {
                arrangementRequest = null
                showArrangement = false
            }
            grouping != null -> grouping = null
            advancedTransformOwner != null -> closeAdvancedTransform()
            preciseTarget != null -> preciseTarget = null
            confirmDelete -> confirmDelete = false
            pendingSavedDelete != null -> pendingSavedDelete = null
            showProjects -> showProjects = false
            showExport -> showExport = false
            showExportRecovery -> showExportRecovery = false
            composedCubicBoolean != null -> cubicBooleanDraft = null
            !chrome -> chrome = true
            cancelGesture() -> notice = "Unfinished gesture canceled."
            draftSelection != null || compoundSelection?.operations?.isNotEmpty() == true ||
                retouchSource != null || retouchSourceImage != null -> {
                clearToolDrafts()
                notice = "Unapplied tool draft cleared."
            }
            else -> requestDeparture(ProDestination.Back)
        }
    }
    fun requestSwitch(mode: WorkspaceMode) {
        if (mode == WorkspaceMode.PRO) return
        val transfer = onRequestRegularTransfer
        if (mode == WorkspaceMode.PHOTO && transfer != null) {
            if (!canEditDocument() || confirmDelete) return
            if (cancelGesture()) {
                notice = "Unfinished gesture canceled. Your completed edits are kept."
                return
            }
            if (hasUnresolvedToolDraft()) return
            val snapshot = readySnapshot() ?: return
            showFile = false
            showAdd = false
            transfer(document, snapshot)
        } else requestDeparture(ProDestination.Switch(mode))
    }

    fun openWorkingDraft(key: String) {
        if (!canEditDocument() || cancelGesture() || hasUnresolvedToolDraft()) return
        val snapshot = readySnapshot() ?: return
        showProjects = false
        onOpenWorkingDraft?.invoke(key, document, snapshot)
    }

    suspend fun revokeNativeRestoration(nativeOwner: String): Boolean {
        return try {
            val changed = withContext(Dispatchers.IO) {
                // Read and resolve the current durable record under the journal lock;
                // the startup UI read may still be pending or have become stale.
                exportJournal.suppressNativeRestores(listOf(ExportWorkspace.PRO to nativeOwner))
            }
            changed.firstOrNull()?.let { pendingExport = it }
            true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            notice = "Could not record Discard. Your Pro work remains open."
            false
        }
    }

    fun deleteCurrentWork() {
        if (busy || exporting || pendingDeparture != null) return
        val token = operationToken()
        val before = latestDocument
        val beforeSession = workspaceSnapshot()
        busy = true
        scope.launch {
            try {
                deleteError = null
                val revoke = onRevokeWorkingSession
                val revoked = if (revoke != null) revoke(beforeSession.nativeOwnerKey())
                    else revokeNativeRestoration(beforeSession.nativeOwnerKey())
                if (!revoked) {
                    deleteError = "Could not record Delete. Your Pro work remains open."
                    return@launch
                }
                if (!owns(token) || latestDocument != before) {
                    deleteError = "The work changed. Choose Delete again."
                    return@launch
                }
                val clean = ProDocument()
                resetDocument = null
                documentEstablished = false
                finishedOutput = false
                addPickerOwner = null
                cancelDeparture()
                clearToolDrafts()
                layerEditDraft = null
                preciseTarget = null
                dragStart = null
                history = ProHistory()
                saveTarget = ProSaveTarget(nextWorkId++)
                entryDocument = clean
                baselines = mapOf(saveTarget.workId to ProWorkBaseline(clean))
                selected = 0
                section = ProSection.LAYERS
                transform = ProTransform.SIZE
                val defaults = ProWorkspaceSession()
                selectionKind = defaults.selectionKind
                retouchKind = defaults.retouchKind
                brushColor = defaults.brushColor
                brushSize = defaults.brushSize
                brushOpacity = defaults.brushOpacity
                brushDynamicsEnabled = defaults.brushDynamicsEnabled
                brushSettings = defaults.brushSettings
                brushStylusTilt = defaults.brushStylusTilt
                moveGuideSnap = defaults.moveGuideSnap
                artboardRulers = defaults.artboardRulers
                eraserMode = defaults.eraserMode
                retouchRadius = defaults.retouchRadius
                retouchStrength = defaults.retouchStrength
                chrome = true
                expanded = true
                preview = null
                resetGeneration++
                confirmDelete = false
                publishDocument(clean)
                notice = "Current Pro work deleted."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                deleteError = "Could not record Delete. Your Pro work remains open."
            } finally { busy = false }
        }
    }

    fun resetAllEdits() {
        if (!canEditDocument() || cancelGesture() || hasUnresolvedToolDraft()) return
        val token = operationToken()
        val before = latestDocument
        val legacy = resetDocument
        val selectedImage = before.layers.getOrNull(selected)?.let { it.kind == ProLayerKind.IMAGE } == true
        val imageIndex = if (selectedImage) before.layers.take(selected).count { it.kind == ProLayerKind.IMAGE } else 0
        busy = true
        scope.launch {
            try {
                val neutral = withContext(Dispatchers.IO) {
                    val geometry = ProImageGeometry.recover(resolver, ProStore.SavedProject(before, legacy ?: before))
                    ProImageGeometry.reset(geometry.document, geometry.resetDocument)
                }
                if (!owns(token) || latestDocument != before) return@launch
                if (neutral == null) {
                    notice = "Could not verify original layer placement. Your edits are kept."
                    return@launch
                }
                if (neutral == before) {
                    notice = "The Pro work is already reset."
                    return@launch
                }
                if (commit(neutral, allowBusy = true)) {
                    clearToolDrafts()
                    selected = imageIndex.coerceAtMost(neutral.layers.lastIndex).coerceAtLeast(0)
                    if (neutral.layers.isEmpty()) section = ProSection.CANVAS
                    notice = "Pro edits reset. Undo restores the previous work."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice = "Could not reset all edits. Your Pro work is kept."
            } finally { busy = false }
        }
    }

    fun saveFailure(reason: ProjectSaveFailure): String = when (reason) {
        ProjectSaveFailure.INVALID_NAME -> "Choose a valid project name."
        ProjectSaveFailure.INVALID_DOCUMENT -> ProInvalidSaveContent
        ProjectSaveFailure.FULL -> "The saved project limit is reached. Choose an existing project explicitly or delete a saved project."
        ProjectSaveFailure.TOO_LARGE -> "This project exceeds the saved edit limit. Your current work and previous save are kept."
        ProjectSaveFailure.TARGET_CHANGED -> "The saved project changed. Cancel and use Save project as, or reopen it before replacing."
        ProjectSaveFailure.STORAGE_FAILURE -> "Could not save. Check available storage and retry."
    }
    suspend fun finishProjectSave(
        request: ProSaveRequest,
        project: NamedProjectRef,
        awaitWorkingRecovery: (suspend (ProWorkspaceSession) -> NativeWorkFailure?)?
    ) {
        val sameOwner = request.token.ownerId == operationToken().ownerId
        val exact = sameOwner && ownsCapture(request.token, request.document, request.session)
        // A completed update may advance the baseline without taking over newer work's target.
        if (sameOwner && (exact || saveTarget.savedRef?.id == project.id)) {
            val saved = workspaceSnapshot().saved(request.document, project)
            if (exact) {
                history = saved.history
                saveTarget = saved.saveTarget
                baselines = saved.baselines
                entryDocument = saved.entryDocument ?: entryDocument
            } else {
                installMetadata(saved)
            }
        }
        val recoveryFailure = if (exact && awaitWorkingRecovery != null) {
            val savedSession = workspaceSnapshot()
            try {
                onSession(savedSession)
                awaitWorkingRecovery(savedSession)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                NativeWorkFailure.STORAGE
            }
        } else null
        showSave = false
        retrySave = null
        projectDialogs.saveRejectedTarget.value = null
        projectDialogs.saveRejectedReason.value = null
        val departure = pendingDeparture
        if (exact && departure?.token?.operationId == request.token.operationId) {
            pendingDeparture = departure.copy(session = workspaceSnapshot())
            departureStage = ProDepartureStage.READY
        } else if (departure != null) {
            cancelDeparture()
        }
        notice = when {
            !exact || !ownsCapture(request.token, request.document, request.session) ->
                "Captured Pro revision saved. Newer work remains unsaved."
            recoveryFailure != null -> "Pro project saved. Working recovery could not be updated."
            else -> "Editable Pro project saved"
        }
    }

    fun saveProject(request: ProSaveRequest) {
        if (projectDialogs.saveRejectedTarget.value != null) return
        if (busy || exporting) return
        if (!ownsCapture(request.token, request.document, request.session)) {
            cancelSave()
            notice = "The work changed. Choose Save again for the current document."
            return
        }
        savingProject = true
        busy = true
        saveError = null
        projectDialogs.saveRejectedTarget.value = null
        projectDialogs.saveRejectedReason.value = null
        retrySave = request
        val ordinarySave = pendingDeparture == null
        if (!ordinarySave) departureStage = ProDepartureStage.SAVING
        draftName = request.name
        scope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    try {
                        verifyProManagedOriginals(context, request.document, request.session.resetDocument) {
                            job.ensureActive()
                        }
                    } catch (_: ProMaskSource.Changed) {
                        throw ProOriginalSaveFailure(
                            "An imported layer no longer matches its original. Restore the original layer before saving. " +
                                "Current work kept."
                        )
                    } catch (_: NativeWorkUnavailable) {
                        throw ProOriginalSaveFailure(
                            "An imported layer could not be verified. Make its original available before saving. " +
                                "Current work kept."
                        )
                    }
                    job.ensureActive()
                    saveCapturedProject?.invoke(request.intent, request.document, request.session)
                        ?: ProNamedSaveOutcome(ProStore.saveNamed(
                            context, request.intent, request.document, request.session.resetDocument
                        ))
                }
                pendingReplace = null
                when (val result = outcome.result) {
                    is ProjectSaveResult.Saved -> finishProjectSave(
                        request, result.project, outcome.awaitWorkingRecovery.takeIf { ordinarySave }
                    )
                    is ProjectSaveResult.Exists -> {
                        pendingReplace = request.copy(
                            name = result.project.name,
                            intent = ProjectSaveIntent.Replace(result.project)
                        )
                        showSave = true
                    }
                    is ProjectSaveResult.Rejected -> {
                        saveError = saveFailure(result.reason)
                        projectDialogs.saveRejectedTarget.value = request.takeIf {
                            result.reason == ProjectSaveFailure.TARGET_CHANGED ||
                                result.reason == ProjectSaveFailure.FULL ||
                                result.reason == ProjectSaveFailure.TOO_LARGE ||
                                result.reason == ProjectSaveFailure.INVALID_DOCUMENT
                        }
                        projectDialogs.saveRejectedReason.value = result.reason
                        showSave = true
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: ProOriginalSaveFailure) {
                pendingReplace = null
                retrySave = null
                projectDialogs.saveRejectedTarget.value = request
                projectDialogs.saveRejectedReason.value = ProjectSaveFailure.INVALID_DOCUMENT
                saveError = problem.message
                showSave = true
            } catch (_: Exception) {
                saveError = saveFailure(ProjectSaveFailure.STORAGE_FAILURE)
                showSave = true
            } finally {
                savingProject = false
                busy = false
            }
        }
    }
    fun startSave(asCopy: Boolean = false) {
        if (projectDialogs.saveRejectedTarget.value != null) return
        if (busy || exporting) return
        if (cancelGesture()) {
            notice = "Unfinished gesture canceled. Save the completed result."
            return
        }
        if (hasUnresolvedToolDraft()) return
        if (!ProMath.valid(document)) {
            notice = "Add a layer before saving this setup."
            return
        }
        val departure = pendingDeparture
        if (departure != null && !ownsCapture(departure.token, departure.document, departure.session)) {
            cancelDeparture()
            notice = "The work changed. Choose the departure again."
            return
        }
        saveError = null
        retrySave = null
        projectDialogs.saveRejectedTarget.value = null
        projectDialogs.saveRejectedReason.value = null
        val snapshot = readySnapshot() ?: return
        val ref = saveTarget.savedRef
        val token = departure?.token ?: operationToken()
        if (!asCopy && ref != null) {
            if (!linkedDraftDirty && !snapshot.isDirty(document) && departure == null) {
                notice = "Already saved."
                return
            }
            saveProject(ProSaveRequest(ref.name, document, snapshot, token,
                ProjectSaveIntent.Update(ref)))
        } else {
            draftName = if (asCopy) saveTarget.name?.let { "$it copy" }.orEmpty() else ""
            showSave = true
            if (departure != null) departureStage = ProDepartureStage.SAVING
        }
    }
    fun saveRejectedAsCopy(request: ProSaveRequest) {
        if (projectDialogs.saveRejectedTarget.value !== request ||
            projectDialogs.saveRejectedReason.value != ProjectSaveFailure.TARGET_CHANGED || busy || exporting) return
        if (!ownsCapture(request.token, request.document, request.session)) {
            cancelSave()
            notice = "The work changed. Choose Save again for the current document."
            return
        }
        cancelSave()
        startSave(asCopy = true)
    }
    fun openProjects() {
        if (busy || exporting || pendingDeparture != null) return
        openError = null
        showProjects = true
        scope.launch {
            savedNames = withContext(Dispatchers.IO) { ProStore.names(context) }
        }
    }
    fun openProject(name: String) {
        showProjects = false
        requestDeparture(ProDestination.OpenProject(name))
    }

    fun changeSaveName(name: String) {
        if (projectDialogs.saveRejectedTarget.value != null) return
        if (!busy && (retrySave == null || retrySave?.intent is ProjectSaveIntent.Create)) {
            draftName = name
            retrySave = null
            projectDialogs.saveRejectedTarget.value = null
            projectDialogs.saveRejectedReason.value = null
            saveError = null
        }
    }

    fun submitSaveName() {
        if (projectDialogs.saveRejectedTarget.value != null) return
        val request = retrySave ?: ProSaveRequest(draftName, document, readySnapshot() ?: return,
            pendingDeparture?.token ?: operationToken(), ProjectSaveIntent.Create(draftName))
        saveProject(request)
    }

    fun prepareSavedProjectDelete(name: String) {
        if (busy || !showProjects || pendingSavedDelete != null) return
        busy = true
        openError = null
        scope.launch {
            try {
                val target = withContext(Dispatchers.IO) {
                    ProStore.deletionTarget(context, name)
                }
                if (showProjects) {
                    pendingSavedDelete = target
                    if (target == null) {
                        openError = "Saved project changed or could not be checked for deletion."
                    }
                }
            } finally { busy = false }
        }
    }

    fun confirmSavedProjectDelete(ref: NamedProjectRef) {
        if (busy || pendingSavedDelete != ref) return
        busy = true
        scope.launch {
            try {
                val deleted = withContext(Dispatchers.IO) {
                    ProStore.deleteNamed(context, ref)
                }
                if (deleted) {
                    val matching = (history.undo + history.redo).filter {
                        it.saveTarget.savedRef?.id == ref.id
                    }.map { it.saveTarget.workId }.toSet() +
                        listOfNotNull(saveTarget.workId.takeIf { saveTarget.savedRef?.id == ref.id })
                    baselines = baselines.mapValues { (work, baseline) ->
                        if (work in matching) ProWorkBaseline(baseline.cleanDocument) else baseline
                    }
                    if (saveTarget.savedRef?.id == ref.id) {
                        saveTarget = saveTarget.copy(name = null, savedRef = null)
                    }
                    history = history.forgetSavedProject(ref.id)
                }
                savedNames = withContext(Dispatchers.IO) { ProStore.names(context) }
                pendingSavedDelete = null
                if (deleted) notice = "Saved Pro project deleted."
                else openError = "Saved project changed or could not be deleted."
            } finally { busy = false }
        }
    }

    fun resolved(request: ProDepartureRequest): Pair<ProDocument, ProWorkspaceSession> =
        if (request.discard) request.session.discarded(request.document)
        else request.document to request.session

    fun retainedReplacement(request: ProDepartureRequest): ProRetainedReplacement? {
        val action = request.destination as? ProDestination.ReplaceImage ?: return null
        val (retained, _) = resolved(request)
        val targetId = action.layer.layerId
        val placementId = action.layer.nativePlacementId
        val index = when {
            targetId != null -> retained.indexOfLayerId(targetId)
            retained === request.document -> action.index
            else -> retained.layers.withIndex().singleOrNull { candidate ->
                candidate.value === action.layer ||
                    (placementId != null && candidate.value.nativePlacementId == placementId)
            }?.index ?: -1
        }
        val layer = retained.layers.getOrNull(index) ?: return null
        val typed = action.layer.precisionPng16 != null
        if (layer.kind != ProLayerKind.IMAGE || (layer.precisionPng16 != null) != typed) return null
        if (!typed) {
            if (layer.originalIdentity != null || layer.compoundMask != null ||
                layer.paintedMask?.linkedSelection != null) return null
            val tree = retained.layerTree
            if (tree != null && (layer.layerId?.let(tree::canEdit) != true ||
                    tree.paintOrder.getOrNull(index) != layer.layerId)) return null
        }
        return ProRetainedReplacement(retained, index, layer)
    }

    fun ownsRetainedReplacement(request: ProDepartureRequest, target: ProRetainedReplacement): Boolean {
        if (pendingDeparture !== request || !ownsCapture(request.token, request.document, request.session)) return false
        val current = retainedReplacement(request) ?: return false
        return current.document === target.document && current.index == target.index && current.layer === target.layer
    }

    suspend fun finishDeparture(
        request: ProDepartureRequest,
        prepared: ProDocument? = null,
        preparedReset: ProDocument? = null,
        project: NamedProjectRef? = null,
        replacementOnly: Boolean = false,
        preparedSelection: Int? = null,
        openedNamedProject: NamedProject<ProStore.SavedProject>? = null,
        priorRecoverySuperseded: Boolean = false,
        prepareSourceAdoption: (() -> Unit)? = null,
        adoptPreparedSources: (() -> Unit)? = null,
        replacementTarget: ProRetainedReplacement? = null
    ): Boolean {
        val replacement = request.destination as? ProDestination.ReplaceImage
        fun ownsPreparedDeparture(): Boolean =
            if (replacement != null && replacement.layer.precisionPng16 == null) {
                replacementTarget != null && preparedSelection == replacementTarget.index &&
                    ownsRetainedReplacement(request, replacementTarget)
            } else {
                pendingDeparture?.token?.operationId == request.token.operationId &&
                    ownsCapture(request.token, request.document, request.session)
            }

        if (!ownsPreparedDeparture()) {
            cancelDeparture()
            notice = "The work changed. The pending action was canceled."
            return false
        }
        if (prepared != null && prepareSourceAdoption != null) {
            withContext(Dispatchers.IO) { prepareSourceAdoption() }
            if (!ownsPreparedDeparture()) {
                cancelDeparture()
                notice = "The work changed. The pending action was canceled."
                return false
            }
        }
        if (request.discard && !priorRecoverySuperseded) {
            val wasBusy = busy
            busy = true
            val recorded = try { revokeNativeRestoration(request.session.nativeOwnerKey()) }
                finally { busy = wasBusy }
            if (!recorded) {
                departureStage = ProDepartureStage.PROMPT
                return false
            }
            if (!ownsPreparedDeparture()) {
                cancelDeparture()
                notice = "The work changed. The pending action was canceled."
                return false
            }
        }
        val (retained, retainedSession) = resolved(request)
        if (prepared != null) adoptPreparedSources?.invoke()
        clearToolDrafts()
        installMetadata(retainedSession)
        if (prepared == null) {
            publishDocument(retained)
            onSession(workspaceSnapshot().copy(
                viewportAspect = retained.canvasAspectRatio,
                contentRevision = contentRevision, sourceRevision = sourceRevision
            ))
            cancelDeparture()
            when (val destination = request.destination) {
                ProDestination.Back -> onBack()
                is ProDestination.Switch -> onSwitch(destination.mode)
                else -> Unit
            }
            return true
        }
        val relinking = request.destination is ProDestination.RelinkOriginal
        val originalReset = retainedSession.resetDocument
        val nextReset = if (relinking && originalReset == null) null
            else if (replacementOnly && !relinking) originalReset else preparedReset
        val nextTarget = if (replacementOnly) retainedSession.saveTarget
            else ProSaveTarget(nextWorkId++, project?.name, project)
        val before = ProHistoryEntry(retained, retainedSession.resetDocument,
            retainedSession.selectedLayer, retainedSession.saveTarget)
        val nextSelection = (preparedSelection ?: if (replacementOnly) retainedSession.selectedLayer else 0)
            .coerceIn(0, prepared.layers.lastIndex.coerceAtLeast(0))
        val after = ProHistoryEntry(prepared, nextReset, nextSelection, nextTarget)
        history = retainedSession.history.checkpoint(before, after)
        saveTarget = nextTarget
        resetDocument = nextReset
        selected = nextSelection
        if (!replacementOnly) {
            documentEstablished = true
            finishedOutput = prepared.linkedFinishes.isNotEmpty()
            entryDocument = prepared
            baselines = baselines + (nextTarget.workId to ProWorkBaseline(
                prepared, prepared.takeIf { project != null }
            ))
            viewport = ProViewport()
            resetGeneration++
            section = if (prepared.layers.isEmpty()) ProSection.CANVAS else ProSection.LAYERS
            showLayerProperties = false
            showAdd = false
        }
        chrome = true
        expanded = true
        preview = null
        publishDocument(prepared)
        cancelDeparture()
        if (openedNamedProject != null) {
            onOpenedNamedProject?.invoke(openedNamedProject, workspaceSnapshot().copy(
                documentEstablished = true, viewportAspect = prepared.canvasAspectRatio
            ))
        }
        notice = when {
            relinking -> "Original relinked. Layer edits preserved."
            replacementOnly -> "Source replaced. Layer edits preserved."
            project != null -> "Pro project opened"
            request.destination is ProDestination.ImportLayered -> when (request.destination.format) {
                ProLayeredFormat.EMBEDDED_PRO -> "Pro project package opened."
                ProLayeredFormat.LINKED_PRO -> "Linked Pro project opened."
                else -> "${request.destination.format.label} opened as a new Pro document."
            }
            ProMath.sizedBlankCanvas(prepared) -> "Blank canvas ready."
            prepared.layers.isEmpty() -> "New canvas. Add a layer before saving."
            else -> "Photo opened as a new Pro document."
        }
        return true
    }

    fun confirmLayeredImport(review: ProLayeredImportReview.Pending) {
        if (busy || layeredImportReview !== review) return
        busy = true
        scope.launch {
            val prepared = review.take()
            if (prepared == null) {
                busy = false
                return@launch
            }
            layeredImportReview = null
            var adopted = false
            try {
                val selected = prepared.selectedLayerId?.let(prepared.document::indexOfLayerId)?.takeIf { it >= 0 }
                adopted = finishDeparture(review.departure, prepared.document, prepared.reset,
                    preparedSelection = selected, prepareSourceAdoption = prepared::prepareAdoption,
                    adoptPreparedSources = prepared::adopted)
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: OutOfMemoryError) {
                cancelDeparture()
                notice = "Not enough memory to open this ${review.format.label} file. Current work kept."
            } catch (_: Exception) {
                cancelDeparture()
                notice = "Could not open this ${review.format.label} file. Current work kept."
            } finally {
                if (!adopted) withContext(NonCancellable + Dispatchers.IO) { prepared.discardUnadopted() }
                busy = false
            }
        }
    }

    // A tracked gesture still holds a history entry with the previous save target.
    val inlineSaveReady = inlineSaveAcknowledgement != null && dragStart == null && layerEditDraft == null
    SideEffect {
        val lostGroup = activeGroupId?.let { document.layerTree?.node(it) !is ProLayerNode.Group } == true
        var unavailableIncomingContext = false
        // A same-owner replacement can arrive while pointer input still owns its old draft.
        if (session.ownerId == ownerId && session.contentRevision > contentRevision) {
            unavailableIncomingContext = session.settledContext?.let {
                session.settledContextDocument !== document ||
                    it.normalizedFor(document, session.saveTarget.workId,
                        session.contentRevision, session.sourceRevision).selectionUnavailable
            } == true
            clearToolDrafts()
            installMetadata(session)
            documentEstablished = session.documentEstablished
            contentRevision = session.contentRevision
            sourceRevision = session.sourceRevision
        }
        if (lostGroup || unavailableIncomingContext) {
            clearToolDrafts()
            selected = -1
            section = ProSection.LAYERS
            viewport = ProViewport()
            retainedSettledContext = NativeProViewContext.neutral(saveTarget.workId, contentRevision, sourceRevision)
            retainedContextDocument = document
            notice = PRO_VIEW_FALLBACK_NOTICE
        }
        val acknowledgement = inlineSaveAcknowledgement
        var settled = false
        if (acknowledgement != null) {
            val current = workspaceSnapshot()
            val ownsSave = current.nativeOwnerKey() == acknowledgement.ownerKey &&
                current.saveTarget.savedRef == acknowledgement.previousTarget
            if (ownsSave && inlineSaveReady) {
                val saved = current.saved(acknowledgement.capturedDocument, acknowledgement.saved)
                saveTarget = saved.saveTarget
                history = saved.history
                baselines = saved.baselines
                entryDocument = saved.entryDocument ?: entryDocument
            }
            settled = !ownsSave || inlineSaveReady
        }
        if (canCaptureSettledContext()) {
            retainedSettledContext = captureSettledContext()
            retainedContextDocument = document
        }
        persistSession()
        if (settled && acknowledgement != null) onInlineSaveAcknowledged(acknowledgement)
    }
    DisposableEffect(ownerId) {
        onDispose {
            effectActionState = null
            cancelGesture()
        }
    }
    BackHandler { requestBack() }

    fun publishOrdinaryPhotos(owner: ProAddPhotoRequest, layers: List<ProLayer>): Boolean {
        val current = owner.document
        val original = resetDocument ?: current.copy(layers = listOf(layers.first()))
        val next = layers.fold<ProLayer, ProDocument?>(current) { before, layer ->
            before?.let { ProMath.insert(it, layer) }
        }
        if (next == null || !commit(next.copy(
                sourceCanvasSetup = current.sourceCanvasSetup ?: ProCanvasSetup.from(current)
            ), original, allowBusy = true)) {
            notice = "The selected photos do not fit in this layer hierarchy."
            return false
        }
        selectLayer(current.layers.size + layers.lastIndex)
        section = ProSection.LAYERS
        showAdd = false
        return true
    }
    fun publishPrecisionPhoto(owner: ProAddPhotoRequest, next: ProDocument) {
        val setup = owner.document.sourceCanvasSetup ?: ProCanvasSetup.from(owner.document)
        if (commit(next.copy(sourceCanvasSetup = setup), resetDocument ?: owner.document, allowBusy = true)) {
            selectLayer(owner.document.layers.size)
            section = ProSection.LAYERS
            showAdd = false
            next.layers.last().precisionPng16?.profileEdits?.convertedTo?.let { working ->
                notice = "Photo added in the project’s ${working.label} working profile."
            }
        } else if (notice.isBlank()) {
            notice = "The selected 16-bit photo could not be added."
        }
    }

    ProAddPhotoPicker(
        addPickerOwner,
        consume = { owner ->
            if (addPickerOwner?.token?.operationId != owner.token.operationId) false
            else {
                addPickerOwner = null
                true
            }
        },
        isCurrent = { owner ->
            owns(owner.token) && latestDocument == owner.document && pendingDeparture == null
        },
        setBusy = { busy = it },
        publishOrdinary = ::publishOrdinaryPhotos,
        publish = ::publishPrecisionPhoto,
        showNotice = { notice = it }
    )
    fun openImagePicker(precision: Boolean = false) {
        if (!busy && !exporting && pendingDeparture == null && subjectBackgroundRequest == null &&
            document.layers.size < ProMath.MAX_LAYERS && (!precision || canAddPrecisionPhoto(document))) {
            if (cancelGesture() || hasUnresolvedToolDraft()) return
            addPickerOwner = ProAddPhotoRequest(operationToken(), document, precision)
        } else if (precision) {
            notice = "Open an eligible full-frame 16-bit photo or layer stack before adding a 16-bit photo."
        } else notice = "Maximum of 12 layers reached."
    }
    fun ownsSubjectBackgroundRequest(request: ProSubjectBackgroundRequest): Boolean {
        val target = request.owner
        return subjectBackgroundRequest === request && subjectBackgroundLayerId == request.subjectId &&
            section == ProSection.SUBJECT && !exporting && pendingDeparture == null && owns(request.token) &&
            target.document === latestDocument && target.history === history && target.index == selected &&
            latestDocument.layers.getOrNull(selected) === target.layer && canEditLayer(selected) &&
            latestSession.ownerId == ownerId && latestSession.contentRevision <= contentRevision
    }

    fun commitSubjectBackground(
        next: ProDocument?, subjectId: String, message: String, allowBusy: Boolean = false
    ) {
        if (next == null) {
            notice = "The current background could not be changed."
            return
        }
        if (next == latestDocument) return
        val index = next.indexOfLayerId(subjectId)
        if (index >= 0 && commit(next, allowBusy = allowBusy, nextSelection = index)) {
            selected = index
            notice = message
        }
    }

    fun receiveSubjectBackground(request: ProSubjectBackgroundRequest, uri: Uri?) {
        if (!ownsSubjectBackgroundRequest(request)) {
            if (subjectBackgroundRequest === request) subjectBackgroundRequest = null
            return
        }
        if (uri == null) {
            subjectBackgroundRequest = null
            notice = "Background photo selection canceled."
            return
        }
        busy = true
        scope.launch {
            try {
                val next = withContext(Dispatchers.IO) {
                    require(uri.scheme == "content")
                    try {
                        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: SecurityException) {}
                    var size: ProPixelSize? = null
                    // Metadata can survive a damaged pixel payload. Check one bounded decode before replacing a layer.
                    ImagePipeline.decode(resolver, uri, 96, 9_216) { width, height ->
                        size = ProPixelSize(width, height)
                    }.recycle()
                    ProSubjectBackground.photo(request.owner.document, request.subjectId, uri.toString(), requireNotNull(size))
                }
                if (ownsSubjectBackgroundRequest(request)) {
                    commitSubjectBackground(next, request.subjectId, "Background photo set.", allowBusy = true)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                if (ownsSubjectBackgroundRequest(request)) notice = "There is not enough memory to open this background photo."
            } catch (_: Exception) {
                if (ownsSubjectBackgroundRequest(request)) notice = "The background photo could not be opened."
            } finally {
                if (subjectBackgroundRequest === request) subjectBackgroundRequest = null
                busy = false
            }
        }
    }

    val launchedDeparture = pendingDeparture
    val launchedBackground = subjectBackgroundRequest
    val departurePhotoPicker = key(launchedDeparture?.token?.operationId, launchedBackground?.token?.operationId) {
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) photoResult@{ uri ->
        if (launchedBackground != null) {
            receiveSubjectBackground(launchedBackground, uri)
            return@photoResult
        }
        val request = launchedDeparture
        if (request != null && pendingDeparture?.token?.operationId == request.token.operationId &&
            departureStage == ProDepartureStage.PICKER) {
            if (uri == null) {
                cancelDeparture()
                notice = "Photo opening canceled. Current work kept."
            } else {
                departureStage = ProDepartureStage.LOADING
                busy = true
                scope.launch {
                    try {
                        val replacementTarget = if (request.destination is ProDestination.ReplaceImage) {
                            requireNotNull(retainedReplacement(request)) { ProReplaceTargetRefusal }
                        } else null
                        val prepared = withContext(Dispatchers.IO) {
                            if (replacementTarget != null && replacementTarget.layer.precisionPng16 == null) {
                                require(ownsRetainedReplacement(request, replacementTarget)) { ProReplaceTargetRefusal }
                            }
                            try {
                                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            } catch (_: SecurityException) {}
                            when (request.destination) {
                                is ProDestination.ReplaceImage -> {
                                    val (retained, index, previous) = checkNotNull(replacementTarget)
                                    if (previous.precisionPng16 != null) {
                                        val job = currentCoroutineContext()
                                        ProPrecisionBridge.verifyReselectedSource(resolver, previous, uri) { job.ensureActive() }
                                        return@withContext retained to index
                                    }
                                    val mask = previous.paintedMask
                                    val clone = previous.authoredClone
                                    val heal = previous.authoredHeal
                                    val liquify = previous.liquify
                                    val hasFilterMask = previous.effectMaskSource() != null
                                    val hasBevel = previous.insetBevelSource() != null
                                    val hasDisplacement = previous.displacementSource() != null
                                    val hasLocalTone = previous.localTone != null
                                    val expected = previous.boundPhotoSource()
                                    val size = if (expected == null) ProImageGeometry.sourceSize(resolver, uri)
                                    else {
                                        val job = currentCoroutineContext()
                                        val verified = try {
                                            ProMaskSource.open(context, uri, 1, 1, expected) { job.ensureActive() }
                                        } catch (_: ProMaskSource.Changed) {
                                            throw IllegalArgumentException(
                                                when {
                                                    hasFilterMask -> "This effect mask belongs to the original photo. Add a new image layer for a different photo."
                                                    hasBevel -> "The inset bevel belongs to the original photo. Add a new image layer for a different photo."
                                                    hasDisplacement -> "The displacement belongs to the original photo. Add a new image layer for a different photo."
                                                    previous.localTone?.hasSpatialStroke == true ->
                                                        "These local adjustments belong to the original photo. Add a new image layer for a different photo."
                                                    hasLocalTone -> "These Dodge & burn strokes belong to the original photo. Add a new image layer for a different photo."
                                                    clone != null -> "These clone strokes belong to the original photo. Add a new image layer for a different photo."
                                                    heal != null -> "These heal strokes belong to the original photo. Add a new image layer for a different photo."
                                                    liquify != null -> "These Liquify strokes belong to the original photo. Add a new layer for a different photo."
                                                    else -> "This mask belongs to the original photo. Add a new image layer for a different photo."
                                                }
                                            )
                                        }
                                        try { verified.source.size } finally { verified.bitmap.recycle() }
                                    }
                                    val imported = ProImageGeometry.recordImport(
                                        previous.copy(uri = uri.toString(), paintedMask = null), size,
                                        placementId = if (hasFilterMask || hasBevel || hasDisplacement || liquify != null || hasLocalTone)
                                            requireNotNull(previous.nativePlacementId)
                                            else (clone ?: heal)?.target?.placementId ?: java.util.UUID.randomUUID().toString(),
                                        placement = previous.sourcePlacement)
                                    val layer = if (mask == null) imported else imported.copy(
                                        paintedMask = mask.rebound(mask.id, requireNotNull(imported.layerId),
                                            requireNotNull(imported.nativePlacementId))
                                    )
                                    val replacement = retained.copy(
                                        layers = retained.layers.toMutableList().also { it[index] = layer }
                                    )
                                    require(ProMath.valid(replacement)) { "The replacement cannot retain the existing layer." }
                                    replacement to index
                                }
                                ProDestination.OpenPhoto -> {
                                    val size = ProImageGeometry.sourceSize(resolver, uri)
                                    val layer = ProImageGeometry.recordImport(
                                        ProLayer(uri.toString(), name = "Original photo").withNewLayerId(), size)
                                    val opened = ProDocument(layers = listOf(layer), background = ProBackground.TRANSPARENT,
                                        sourceAspectRatio = size.aspect, canvasSize = size)
                                    opened.copy(sourceCanvasSetup = ProCanvasSetup.from(opened)) to 0
                                }
                                else -> error("The photo request no longer owns this operation.")
                            }
                        }
                        finishDeparture(request, prepared.first, prepared.first,
                            replacementOnly = replacementTarget != null,
                            preparedSelection = prepared.second, replacementTarget = replacementTarget)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: OutOfMemoryError) {
                        cancelDeparture()
                        notice = "Not enough memory to open this photo. Current work kept."
                    } catch (error: Exception) {
                        cancelDeparture()
                        notice = error.message ?: "Could not open the photo. Current work kept."
                    } finally { busy = false }
                }
            }
        }
    } }

    LaunchedEffect(launchedBackground?.token?.operationId) {
        val request = launchedBackground ?: return@LaunchedEffect
        if (!ownsSubjectBackgroundRequest(request)) {
            if (subjectBackgroundRequest === request) subjectBackgroundRequest = null
            return@LaunchedEffect
        }
        try {
            departurePhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: Exception) {
            subjectBackgroundRequest = null
            notice = "Could not open the background photo picker."
        }
    }

    val layeredDeparture = launchedDeparture?.takeIf { it.destination is ProDestination.ImportLayered }
    val layeredPicker = key("pro-layered-file", layeredDeparture?.token?.operationId) {
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) openLayered@{ uri ->
            val request = layeredDeparture ?: return@openLayered
            val format = (request.destination as ProDestination.ImportLayered).format
            if (pendingDeparture?.token != request.token || departureStage != ProDepartureStage.PICKER) {
                return@openLayered
            }
            if (uri == null) {
                cancelDeparture()
                notice = "${format.label} import canceled. Current work kept."
                return@openLayered
            }
            if (uri.scheme != "content" || !ownsCapture(request.token, request.document, request.session)) {
                cancelDeparture()
                notice = "The ${format.label} picker no longer owns this work."
                return@openLayered
            }
            departureStage = ProDepartureStage.LOADING
            busy = true
            scope.launch {
                var opened: ProLayeredOpened? = null
                var linked: LinkedProProjectFile.Plan? = null
                var adopted = false
                try {
                    withContext(Dispatchers.IO) {
                        val job = currentCoroutineContext()
                        val input = resolver.openInputStream(uri)
                            ?: throw java.io.IOException("Could not read the selected ${format.label} file.")
                        input.buffered().use { stream ->
                            if (format == ProLayeredFormat.LINKED_PRO) {
                                linked = LinkedProProjectFile.read(context, stream) { job.ensureActive() }
                            } else opened = format.open(context, uri, stream) { job.ensureActive() }
                        }
                    }
                    val linkPlan = linked
                    if (linkPlan != null) {
                        if (pendingDeparture?.token == request.token &&
                            ownsCapture(request.token, request.document, request.session)) {
                            linkedOriginalsRequest = ProLinkedOriginalsRequest(request, linkPlan)
                        } else {
                            cancelDeparture()
                            notice = "The work changed. Open the linked project again."
                        }
                        return@launch
                    }
                    val prepared = requireNotNull(opened)
                    if (prepared.notes.any { it.requiresImportConfirmation } &&
                        pendingDeparture?.token == request.token &&
                        ownsCapture(request.token, request.document, request.session)) {
                        layeredImportReview = ProLayeredImportReview.Pending(format, request, prepared)
                        opened = null
                        return@launch
                    }
                    val target = prepared.selectedLayerId?.let(prepared.document::indexOfLayerId)?.takeIf { it >= 0 }
                    adopted = finishDeparture(request, prepared.document, prepared.reset, preparedSelection = target,
                        prepareSourceAdoption = prepared::prepareAdoption, adoptPreparedSources = prepared::adopted)
                    if (adopted && prepared.notes.isNotEmpty()) {
                        layeredImportReview = ProLayeredImportReview.Details(format, prepared.notes)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: OutOfMemoryError) {
                    cancelDeparture()
                    notice = "Not enough memory to open this ${format.label} file. Current work kept."
                } catch (error: Exception) {
                    cancelDeparture()
                    notice = (error.message ?: "Could not open the ${format.label} file.") + " Current work kept."
                } finally {
                    if (!adopted) withContext(NonCancellable + Dispatchers.IO) { opened?.discardUnadopted() }
                    busy = false
                }
            }
        }
    }

    val typedOriginalPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) typedOriginal@{ uri ->
        val request = pendingDeparture ?: return@typedOriginal
        val action = request.destination as? ProDestination.RelinkTypedOriginal ?: return@typedOriginal
        if (departureStage != ProDepartureStage.PICKER) return@typedOriginal
        if (uri == null) {
            cancelDeparture()
            notice = "Original relink canceled. Current work kept."
            return@typedOriginal
        }
        departureStage = ProDepartureStage.LOADING
        busy = true
        scope.launch {
            fun ownsRelink(): Boolean =
                pendingDeparture?.token?.operationId == request.token.operationId &&
                    ownsCapture(request.token, request.document, request.session)

            try {
                val relink = relinkTypedOriginal
                val failure = if (relink == null || !ownsRelink()) NativeWorkFailure.STALE
                    else relink(action.layer, uri, ::ownsRelink)
                if (ownsRelink()) {
                    cancelDeparture()
                    notice = if (failure == null) "Original relinked. Layer edits preserved."
                        else "Could not verify and relink the original. Current work kept."
                }
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(pendingDeparture?.token?.operationId, departureStage) {
        val request = pendingDeparture ?: return@LaunchedEffect
        if (departureStage != ProDepartureStage.READY) return@LaunchedEffect
        if (!ownsCapture(request.token, request.document, request.session)) {
            cancelDeparture()
            notice = "The work changed. Choose the action again."
            return@LaunchedEffect
        }
        when (val action = request.destination) {
            ProDestination.Back, is ProDestination.Switch -> finishDeparture(request)
            ProDestination.NewCanvas -> {
                val neutral = ProDocument()
                val blank = neutral.copy(canvasSize = ProMath.intendedCanvasSize(neutral))
                val established = blank.copy(sourceCanvasSetup = ProCanvasSetup.from(blank))
                finishDeparture(request, established, established)
            }
            ProDestination.OpenPhoto, is ProDestination.ReplaceImage -> {
                if (action is ProDestination.ReplaceImage && retainedReplacement(request) == null) {
                    cancelDeparture()
                    notice = ProReplaceTargetRefusal
                    return@LaunchedEffect
                }
                departureStage = ProDepartureStage.PICKER
                try {
                    departurePhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                } catch (error: Exception) {
                    cancelDeparture()
                    notice = "Could not open the photo picker. Current work kept."
                }
            }
            is ProDestination.RelinkTypedOriginal -> {
                departureStage = ProDepartureStage.PICKER
                try {
                    val types = if (action.layer.precisionPng16?.isTiffSource == true)
                        arrayOf("image/tiff", "image/x-tiff") else arrayOf("image/png")
                    typedOriginalPicker.launch(types)
                } catch (_: Exception) {
                    cancelDeparture()
                    notice = "Could not open the original photo picker. Current work kept."
                }
            }
            is ProDestination.RelinkOriginal -> {
                val (retained, retainedSession) = resolved(request)
                val project = ProStore.SavedProject(retained, retainedSession.resetDocument ?: retained)
                val plan = LinkedProProjectFile.mounted(project, action.id, action.source)
                if (plan == null) {
                    cancelDeparture()
                    notice = "The linked layer changed. Choose the original again."
                } else {
                    departureStage = ProDepartureStage.LOADING
                    linkedOriginalsRequest = ProLinkedOriginalsRequest(request, plan)
                }
            }
            is ProDestination.ImportLayered -> {
                departureStage = ProDepartureStage.PICKER
                try {
                    layeredPicker.launch(action.format.pickerTypes)
                } catch (_: Exception) {
                    cancelDeparture()
                    notice = "Could not open the ${action.format.label} picker. Current work kept."
                }
            }
            is ProDestination.OpenProject -> {
                departureStage = ProDepartureStage.LOADING
                busy = true
                // A child job outlives this effect's READY -> LOADING recomposition.
                scope.launch {
                    try {
                        val loaded = withContext(Dispatchers.IO) {
                            val job = currentCoroutineContext()
                            ProStore.loadNamed(context, action.name)?.let { named ->
                                val saved = named.content
                                verifyProManagedOriginals(context, saved.document, saved.resetDocument) {
                                    job.ensureActive()
                                }
                                NamedProject(named.project, ProImageGeometry.recover(resolver, saved))
                            }
                        }
                        fun ownsOpen() = pendingDeparture?.token == request.token &&
                            ownsCapture(request.token, request.document, request.session)
                        if (loaded == null) {
                            cancelDeparture()
                            openError = "Project unreadable or unavailable. Current work kept."
                            showProjects = true
                        } else if (!ownsOpen()) {
                            cancelDeparture()
                            openError = "The work changed. Choose Open project again."
                            showProjects = true
                        } else if (loaded.content.linkedWork == null && openStandaloneNamedProject != null) {
                            val source = ProStandaloneOpenSource(request.document, request.session, request.discard)
                            val failure = openStandaloneNamedProject(loaded, source, ::ownsOpen)
                            if (failure != null && ownsOpen()) {
                                cancelDeparture()
                                openError = nativeWorkMessage(failure)
                                showProjects = true
                            }
                        } else if (prepareOpenedNamedProject?.invoke(loaded) == false) {
                            cancelDeparture()
                            openError = "Could not reopen the project's working history. Current work kept."
                            showProjects = true
                        } else {
                            finishDeparture(
                                request, loaded.content.document, loaded.content.resetDocument,
                                loaded.project, openedNamedProject = loaded,
                                priorRecoverySuperseded = loaded.content.linkedWork != null &&
                                    prepareOpenedNamedProject != null
                            )
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: ProMaskSource.Changed) {
                        cancelDeparture()
                        openError = "An imported layer no longer matches its saved original. Restore the original layer before trying again. Current work kept."
                        showProjects = true
                    } catch (_: OutOfMemoryError) {
                        cancelDeparture()
                        openError = "Not enough memory to open this project. Current work kept."
                        showProjects = true
                    } catch (error: Exception) {
                        cancelDeparture()
                        openError = "Could not open this project. Current work kept."
                        showProjects = true
                    } finally { busy = false }
                }
            }
        }
    }

    var exportOutputSize by remember(document, safeExportSize) { mutableStateOf<ProPixelSize?>(null) }
    LaunchedEffect(showExport, document, safeExportSize) {
        if (showExport && document.linkedFinishes.isNotEmpty()) {
            exportOutputSize = withContext(Dispatchers.IO) {
                runCatching { ProRaster.outputSize(context, document, safeExportSize) }.getOrNull()
            }
        }
    }

    suspend fun retainExportForRetry(pending: PendingExport, message: String) {
        notice = message
        exportFailure = message
        pendingExport = withContext(Dispatchers.IO) {
            runCatching { exportJournal.failed(pending) }.getOrElse {
                runCatching { exportJournal.read(ExportWorkspace.PRO) }.getOrNull()
            }
        }
        showExportRecovery = pendingExport != null
    }

    suspend fun export(destination: Uri, request: PendingProExportRecipe, pending: PendingExport) {
        val protectedLayers = request.document.layers + request.resetDocument.layers
        if (protectedLayers.any { it.uri.isNotEmpty() && it.uri == destination.toString() }) {
            retainExportForRetry(pending, "Export cannot overwrite an original image.")
            return
        }
        showExportRecovery = false
        notice = "Exporting flattened image…"
        val dimensions = withContext(Dispatchers.Default) {
            val coroutine = currentCoroutineContext()
            val image = ProRaster.renderOutput(context, request.document, request.size, preview = false) {
                coroutine.ensureActive()
            }
            try {
                val sized = ExportSizing.layout(image, request.settings)
                try {
                    withContext(Dispatchers.IO) {
                        writeStagedImage(context.cacheDir,
                            openDestination = {
                                requireSeparateStagedImageDestination(resolver, destination,
                                    protectedLayers.mapNotNull { layer -> layer.uri.takeIf(String::isNotEmpty)?.let(Uri::parse) }
                                        .toSet())
                                exportJournal.copying(pending)
                                resolver.openOutputStream(destination, "wt")
                            },
                            checkActive = { ensureActive() }) { out ->
                            ImageExportWriter.write(sized, request.settings, out)
                        }
                    }
                    val (width, height) = ImageExportWriter.outputDimensions(sized, request.settings)
                    "$width × $height"
                } finally {
                    if (sized !== image) sized.recycle()
                }
            } finally {
                image.recycle()
            }
        }
        withContext(Dispatchers.IO) { exportJournal.discard(pending) }
        pendingExport = null
        notice = "Exported $dimensions. Original media unchanged."
    }

    suspend fun exportLayered(destination: Uri, request: ProOraPreparedExport, pending: PendingExport) {
        showExportRecovery = false
        val format = request.format
        notice = "Writing the verified ${format.label} ${format.outputNoun}…"
        withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            layeredTransfer.copy(request, destination, onCopying = { exportJournal.copying(pending) }) {
                job.ensureActive()
            }
            if (!exportJournal.discard(pending)) error("The ${format.label} export request changed.")
            layeredTransfer.discard(request.stage)
        }
        pendingExport = null
        notice = "${format.label} ${format.outputNoun} exported. Original media unchanged."
    }

    DisposableEffect(layeredTransfer) {
        onDispose { layeredTransfer.releaseReviewsOnDispose() }
    }
    val leasedLayeredReview = layeredExportReview?.stage
    DisposableEffect(layeredTransfer, leasedLayeredReview) {
        onDispose { leasedLayeredReview?.let(layeredTransfer::releaseReview) }
    }
    LaunchedEffect(exportJournal) {
        val restored = withContext(Dispatchers.IO) {
            runCatching { layeredTransfer.reconcile(exportJournal) }
            runCatching { exportJournal.read(ExportWorkspace.PRO) }.getOrNull()
        }
        pendingExport = restored
        val restoredFormat = restored?.let { ProLayeredFormat.fromMime(it.mime) }
        if (restored != null && restoredFormat != null) {
            val unavailable = withContext(Dispatchers.IO) {
                val request = ProOraPreparedExport.decode(restored)
                request == null || runCatching { layeredTransfer.verify(request.stage) }.isFailure
            }
            if (unavailable) exportRecoveryUnavailable =
                "Discard this unreadable request to prepare a new ${restoredFormat.label} export."
        }
        showExportRecovery = restored != null
        exportJournalReady = true
    }

    RecoverableExportPicker(
        pending = pendingExport,
        launchId = exportLaunchId,
        onLaunch = { if (exportLaunchId == it) exportLaunchId = null },
        onLaunchFailed = { pending, error ->
            scope.launch { retainExportForRetry(pending, error.message ?: "Could not open the export destination.") }
        },
        onResult = { pending, response ->
            if (pendingExport?.id == pending.id && !exporting) {
                exporting = true
                scope.launch {
                    try {
                        if (response.resultCode != Activity.RESULT_OK) {
                            val canceled = withContext(Dispatchers.IO) {
                                exportJournal.cancelPicker(pending).also { cleared ->
                                    if (cleared) ProOraPreparedExport.decode(pending)?.stage?.let(layeredTransfer::discard)
                                }
                            }
                            if (canceled) {
                                pendingExport = null
                                showExportRecovery = false
                                notice = "Export canceled."
                            }
                        } else {
                            val destination = response.data?.data
                            val (image, layered) = withContext(Dispatchers.IO) {
                                PendingProExportRecipe.decode(pending) to ProOraPreparedExport.decode(pending)
                            }
                            if (destination == null || (image == null && layered == null)) {
                                if (image == null && layered == null) exportRecoveryUnavailable =
                                    "Discard this unreadable request to start a new Pro export."
                                retainExportForRetry(pending, "The export destination or Pro edits could not be restored.")
                            } else {
                                val claimed = withContext(Dispatchers.IO) { exportJournal.claim(pending, destination) }
                                if (claimed != null) {
                                    pendingExport = claimed
                                    if (layered != null) exportLayered(destination, layered, claimed)
                                    else export(destination, requireNotNull(image), claimed)
                                }
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: OutOfMemoryError) {
                        retainExportForRetry(pending, "Not enough device memory to export this composition.")
                    } catch (error: Exception) {
                        retainExportForRetry(pending, "Export failed: " + (error.message ?: "source unavailable"))
                    } finally {
                        exporting = false
                    }
                }
            }
        }
    )

    fun startExport() {
        if (busy || exporting || !exportJournalReady || !ProMath.valid(document)) return
        if (document.layers.any { it.precisionPng16 != null }) {
            notice = "Bring this work to Regular to export a 16-bit PNG."
            return
        }
        showExport = false
        if (pendingExport != null) {
            showExportRecovery = true
            return
        }
        exportFailure = null
        exportRecoveryUnavailable = null
        val request = PendingProExportRecipe(document, resetDocument ?: document, exportSettings, safeExportSize)
        val format = request.settings.format
        val nativeExportOwner = workspaceSnapshot().nativeOwnerKey()
        busy = true
        scope.launch {
            try {
                val pending = withContext(Dispatchers.IO) {
                    exportJournal.begin(ExportWorkspace.PRO, format.mime,
                        "GZEditorPro_Pro." + format.extension, request.encode(), nativeExportOwner)
                }
                pendingExport = pending
                exportLaunchId = pending.id
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                notice = "Not enough device memory to keep this export request."
            } catch (error: Exception) {
                notice = "Could not keep the Pro export request. " +
                    (error.message ?: "Try reducing the complexity of the project.")
            } finally {
                busy = false
            }
        }
    }

    fun prepareLayeredExport(format: ProLayeredFormat) {
        if (!canEditDocument() || !exportJournalReady) return
        if (pendingExport != null) {
            showExportRecovery = true
            return
        }
        if (!ProMath.valid(document) || cancelGesture() || hasUnresolvedToolDraft()) return
        val snapshot = document
        val token = operationToken()
        val baseline = resetDocument ?: snapshot
        if (format.isNativePortable && (linkedPortableLineage ||
                snapshot.linkedFinishes.isNotEmpty() || baseline.linkedFinishes.isNotEmpty())) {
            notice = "Save this linked work as a native project to retain its Regular lineage."
            return
        }
        val retained = listOf(snapshot, baseline) + (history.undo + history.redo).flatMap {
            listOfNotNull(it.document, it.resetDocument)
        }
        val originals = retained.flatMap { it.layers }.mapNotNull { it.uri.takeIf { value ->
            value.startsWith("content://")
        } }.toSet()
        val name = saveTarget.name ?: "Photo Pro composition"
        val selectionId = active?.layerId
        busy = true
        scope.launch {
            var prepared: ProOraPreparedExport? = null
            try {
                withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    layeredTransfer.reconcile(exportJournal)
                    prepared = layeredTransfer.prepare(snapshot, baseline, originals, name, selectionId, format) { job.ensureActive() }
                }
                if (owns(token) && latestDocument == snapshot) {
                    layeredReviewFailure = null
                    packageReviewOwner = token.takeIf { format.isNativePortable }
                    layeredExportReview = prepared
                } else notice = "The Pro work changed. Prepare the ${format.label} export again."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                notice = "Not enough memory to prepare this ${format.label} ${format.outputNoun}."
            } catch (error: Exception) {
                notice = error.message ?: "Could not prepare this ${format.label} ${format.outputNoun}."
            } finally {
                val release = prepared?.takeUnless { layeredExportReview === it }
                if (release != null) withContext(NonCancellable + Dispatchers.IO) { layeredTransfer.discard(release.stage) }
                busy = false
            }
        }
    }

    fun confirmLayeredExport(review: ProOraPreparedExport) {
        if (layeredExportReview !== review) return
        if (busy || exporting || !exportJournalReady || pendingDeparture != null) return
        if (review.format.isNativePortable &&
            (packageReviewOwner?.let(::owns) != true || latestDocument !== review.primary ||
                (resetDocument ?: latestDocument) != review.reset || latestSession.ownerId != ownerId ||
                latestSession.contentRevision > contentRevision || latestSession.sourceRevision > sourceRevision)) {
            closeLayeredExportReview()
            notice = "The work changed. Prepare the Pro package again."
            return
        }
        if (latestDocument != review.primary) return
        val nativeOwner = workspaceSnapshot().nativeOwnerKey()
        busy = true
        scope.launch {
            try {
                val pending = withContext(Dispatchers.IO) {
                    exportJournal.begin(ExportWorkspace.PRO, review.format.mime,
                        review.format.filename, review.encode(), nativeOwner)
                }
                layeredExportReview = null
                packageReviewOwner = null
                exportFailure = null
                exportRecoveryUnavailable = null
                pendingExport = pending
                exportLaunchId = pending.id
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                layeredReviewFailure = "Not enough memory to keep the ${review.format.label} export."
            } catch (error: Exception) {
                layeredReviewFailure = error.message ?: "Could not keep the ${review.format.label} export."
            } finally {
                busy = false
            }
        }
    }

    fun resolveExportRecovery(pending: PendingExport, retry: Boolean) {
        if (busy || exporting || !showExportRecovery || pendingExport !== pending ||
            (retry && exportRecoveryUnavailable != null)) return
        busy = true
        scope.launch {
            try {
                if (retry) {
                    val next = withContext(Dispatchers.IO) { exportJournal.retry(pending) }
                    if (pendingExport !== pending) return@launch
                    pendingExport = next
                    exportLaunchId = next.id
                } else {
                    withContext(Dispatchers.IO) {
                        if (!exportJournal.discard(pending)) throw java.io.IOException("The export request changed.")
                        ProOraPreparedExport.decode(pending)?.stage?.let(layeredTransfer::discard)
                    }
                    if (pendingExport !== pending) return@launch
                    pendingExport = null
                }
                exportFailure = null
                exportRecoveryUnavailable = null
                showExportRecovery = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                notice = error.message ?: "Could not resolve the pending Pro export."
            } finally {
                busy = false
            }
        }
    }

    // A hardware display list can retain the previous preview after recomposition.
    // Displayed bitmaps are framework/GC owned; only unpublished scratch images are recycled.
    var previewEdge by remember { mutableIntStateOf(940) }
    val memoryClass = remember(context) {
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).memoryClass
    }
    val maxPreviewPixels = when {
        memoryClass >= 256 -> 3_000_000L
        memoryClass >= 128 -> 2_000_000L
        else -> 1_200_000L
    }
    LaunchedEffect(memoryClass, document.canvasAspectRatio, resetGeneration) {
        snapshotFlow { viewport.zoom }.collectLatest { zoom ->
            delay(220)
            previewEdge = when {
                zoom >= 2.5f && memoryClass >= 256 -> 2048
                zoom >= 1.5f && memoryClass >= 128 -> 1600
                zoom >= 1.5f -> 1200
                else -> 940
            }
        }
    }
    fun ownsInsetBevel(owner: ProLayerEditOwner): Boolean =
        section == ProSection.PIXEL && showOrderedEffects && ownsLayerEdit(owner)

    val bevelOwner = insetBevelOpening?.owner ?: insetBevelDraft?.owner
    val visibleBevelOwner = bevelOwner?.takeIf(::ownsInsetBevel)
    LaunchedEffect(bevelOwner, visibleBevelOwner) {
        if (bevelOwner != null && visibleBevelOwner == null &&
            (insetBevelOpening?.owner === bevelOwner || insetBevelDraft?.owner === bevelOwner)) closeInsetBevel()
    }

    fun openSpatialEffect(layer: ProLayer, displacementAxis: ProDisplacementAxis? = null) {
        if (!ownsDocumentDeck() || section != ProSection.PIXEL || !showOrderedEffects ||
            !ProInsetBevel.supports(layer) || !layer.visible || layer.opacity == 0f ||
            insetBevelOpening != null || insetBevelDraft != null ||
            (displacementAxis != null && layer.displacementSource() != null) ||
            latestDocument.effectInstanceCount() >= ProMath.MAX_EFFECT_INSTANCES ||
            (layer.effectStack?.effects?.size ?: 0) >= ProEffectStack.MAX_EFFECTS) return
        cancelDeckSlider()
        val owner = layerEditOwner(layer) ?: return
        insetBevelOpening = ProSpatialEffectOpening(owner, displacementAxis)
    }

    LaunchedEffect(insetBevelOpening) {
        val opening = insetBevelOpening ?: return@LaunchedEffect
        val owner = opening.owner
        val layer = owner.layer
        try {
            val source = withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                readSpatialEffectSource(context, layer, layer.boundPhotoSource()) { job.ensureActive() }
            }
            if (insetBevelOpening === opening && ownsInsetBevel(owner)) {
                val identified = if (layer.layerId == null) layer.withNewLayerId() else layer
                val stack = identified.effectStack ?: ProEffectStack(requireNotNull(identified.effectOwner()))
                val placementId = requireNotNull(identified.nativePlacementId)
                val effect = ProEffectInstance(java.util.UUID.randomUUID().toString(), ProPixelEffect.NONE,
                    insetBevel = if (opening.displacementAxis == null) ProInsetBevel(placementId, source) else null,
                    displacement = opening.displacementAxis?.let { ProDisplacement(placementId, source, it) })
                val modeled = stack.append(effect) ?: return@LaunchedEffect
                insetBevelDraft = ProInsetBevelDraft(owner, effect.id)
                layerEditDraft = ProLayerEditDraft(owner, identified.copy(effectStack = modeled))
                insetBevelOpening = null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (insetBevelOpening === opening) insetBevelError = "Could not verify the original photo."
        }
    }

    fun tuneInsetBevel(edit: ProInsetBevelDraft, update: (ProEffectInstance) -> ProEffectInstance) {
        if (!ownsDocumentDeck() || !ownsInsetBevel(edit.owner) || insetBevelDraft !== edit ||
            insetBevelApply != null) return
        val draft = layerEditDraft?.takeIf { it.owner === edit.owner } ?: return
        val stack = draft.layer.effectStack ?: return
        val effect = stack.effects.singleOrNull { it.id == edit.effectId } ?: return
        val revised = stack.replace(update(effect)) ?: return
        if (revised !== stack) {
            insetBevelError = null
            layerEditDraft = draft.copy(layer = draft.layer.copy(effectStack = revised))
        }
    }

    fun applyInsetBevel(edit: ProInsetBevelDraft) {
        if (!ownsDocumentDeck() || !ownsInsetBevel(edit.owner) || insetBevelDraft !== edit ||
            insetBevelApply != null) return
        val draft = layerEditDraft?.takeIf { it.owner === edit.owner && layerEditFrame?.draft === it } ?: return
        val effect = draft.layer.effectStack?.effects?.singleOrNull { it.id == edit.effectId } ?: return
        insetBevelApply = ProInsetBevelApply(edit, draft, requireNotNull(effect.spatialSource))
    }

    LaunchedEffect(insetBevelApply) {
        val apply = insetBevelApply ?: return@LaunchedEffect
        val edit = apply.edit
        val displacement = apply.draft.layer.effectStack?.effects?.singleOrNull { it.id == edit.effectId }
            ?.displacement != null
        try {
            withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                readSpatialEffectSource(context, edit.owner.layer, apply.source) { job.ensureActive() }
            }
            if (insetBevelApply === apply && insetBevelDraft === edit && ownsInsetBevel(edit.owner) &&
                layerEditDraft === apply.draft) {
                val frame = layerEditFrame?.takeIf { it.draft === apply.draft }
                if (commit(withEditedLayer(edit.owner, apply.draft.layer))) {
                    frame?.let { preview = it.bitmap }
                    closeInsetBevel()
                    selectedOrderedEffect = edit.effectId
                    notice = if (displacement) "Displacement applied." else "Inset bevel applied."
                } else insetBevelError = if (displacement) "The current layer cannot retain this displacement."
                    else "The current layer cannot retain this bevel."
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (insetBevelApply === apply) insetBevelError = if (displacement) {
                "Could not verify the original photo. The displacement draft is still open."
            } else "Could not verify the original photo. The bevel draft is still open."
        } finally {
            if (insetBevelApply === apply) insetBevelApply = null
        }
    }

    fun ownsLocalTone(owner: ProLayerEditOwner): Boolean =
        section == ProSection.RETOUCH && localTone.isOpen && ownsLayerEdit(owner)

    fun beginLocalTone(layer: ProLayer?, point: BrushPoint, width: Int, height: Int): Boolean {
        val owner = layer?.let(::layerEditOwner) ?: return false
        return localTone.begin(owner, point, width, height, sourceRevision, ::ownsLocalTone)
    }

    LaunchedEffect(active, section, saveTarget.workId, sourceRevision, composedContentRevision) {
        if (section != ProSection.RETOUCH) localTone.close()
        else localTone.expire(active, saveTarget.workId, sourceRevision, ::ownsLocalTone)
    }

    val toneDraft = localTone.draft?.takeIf { ownsLocalTone(it.owner) }
    val tonePresentation = toneDraft?.takeIf { localTone.after }
    val sharpenComparison = remember(toneDraft) {
        toneDraft?.let { ProLocalSharpenComparison.capture(it.owner.layer, it.layer) }
    }
    val toneLayerEdit = remember(tonePresentation) {
        tonePresentation?.let { ProLayerEditDraft(it.owner, it.layer) }
    }
    val latestToneLayerEdit by rememberUpdatedState(toneLayerEdit)
    val applyingStrengthDraft = (liquifyState.liquifyApplying as? ProLiquifyApplication.Strength)?.takeIf {
        it.edit === liquifyState.liquifyStrengthEdit && latestDocument === it.owner.document &&
            sourceRevision == it.binding.sourceRevision
    }?.frame?.draft
    val visibleLayerEdit = layerEditDraft?.takeIf {
        (it === applyingStrengthDraft || ownsLayerEdit(it.owner)) &&
            (it !== colorRangeRefinementReview?.draft || it === shownColorRangeRefinement?.draft) &&
            (it.previewDocument != null || it.layer != it.owner.layer)
    } ?: toneLayerEdit
    val panelLayer = visibleLayerEdit?.layer ?: active
    val ordinaryLayerEdit = visibleLayerEdit?.takeUnless { maskStroke?.owner === it.owner }
    val visibleGroupEdit = groupOpacityEdit?.takeIf { ownsGroupEdit(it.first) }
    val visibleGroupDensity = groupDensityEdit?.takeIf { ownsGroupEdit(it.first) }
    val visibleGroupStroke = groupMaskStroke?.takeIf { ownsGroupEdit(it.owner) }
    val shownGroupFilter = groupFilterEditor?.takeIf { ownsGroupFilterEditor(it) }
    val visibleGroupFilter = shownGroupFilter?.preview(document)
    val subjectSourceLayer = active?.takeIf {
        section == ProSection.SUBJECT && !liquifyState.showLiquify && it.liquify == null &&
            !it.hasPhotoPerspective && !it.hasFrozenPaintedPerspective && it.kind == ProLayerKind.IMAGE &&
            it.layerId != null && it.nativePlacementId != null && it.sourceSize != null && it.visible && it.opacity > 0f &&
            it.mask == null && it.compoundMask == null && it.paintedMask?.colorRange == null &&
            it.paintedMask?.linkedSelection == null && it.paintedMask?.importedPixelMask == null && canEditLayer(selected)
    }
    LaunchedEffect(subjectSourceLayer, composedContentRevision, ownerId, saveTarget.workId) {
        clearSubjectDraft()
        val layer = subjectSourceLayer ?: return@LaunchedEffect
        val owner = layerEditOwner(layer) ?: return@LaunchedEffect
        try {
            val prepared = withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                val open = ProMaskSource.open(context, layer, ProSubjectExtraction.MAX_EDGE,
                    ProSubjectExtraction.MAX_PIXELS.toLong(), layer.boundPhotoSource()) { job.ensureActive() }
                val image = open.bitmap
                try {
                    require(open.source.size == layer.sourceSize) { "The photo dimensions changed." }
                    val basis = ProSubjectBasis(requireNotNull(layer.layerId),
                        requireNotNull(layer.nativePlacementId), open.source)
                    val size = ProPixelSize(image.width, image.height)
                    val pixels = IntArray(size.pixelCount.toInt())
                    image.getPixels(pixels, 0, size.width, 0, 0, size.width, size.height)
                    job.ensureActive()
                    ProSubjectFrame(owner, basis, size, pixels,
                        layer.paintedMask?.id ?: java.util.UUID.randomUUID().toString())
                } finally { image.recycle() }
            }
            if (section == ProSection.SUBJECT && ownsLayerEdit(owner)) {
                val prior = layer.paintedMask?.subject?.takeIf { it.guidance.basis == prepared.basis }
                subjectFrame = prepared
                subjectGuidance = prior?.guidance ?: ProSubjectGuidance(prepared.basis)
                subjectResult = prior
                subjectView = if (prior != null && layer.paintedMask?.enabled == true) ProSubjectPreview.AFTER
                    else ProSubjectPreview.BEFORE
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            if (section == ProSection.SUBJECT && ownsLayerEdit(owner)) {
                subjectMessage = "There is not enough memory to prepare this photo."
            }
        } catch (_: Exception) {
            if (section == ProSection.SUBJECT && ownsLayerEdit(owner)) {
                subjectMessage = "This photo could not be verified. Reopen the original photo to try again."
            }
        }
    }
    val visibleSubjectFrame = subjectFrame?.takeIf { section == ProSection.SUBJECT && ownsLayerEdit(it.owner) }
    val visibleSubjectDefringe = subjectDefringe?.takeIf { it.owner === visibleSubjectFrame?.owner && !liquifyState.showLiquify }
    val visibleSubjectOpacity = subjectOpacityEdit?.takeIf { it.owner === visibleSubjectFrame?.owner && !liquifyState.showLiquify }
    val shownMatte = when {
        visibleSubjectDefringe != null -> visibleSubjectDefringe.owner.layer.paintedMask?.subject?.copy(
            defringe = visibleSubjectDefringe.settings.takeIf { visibleSubjectDefringe.after }
        )
        visibleSubjectOpacity != null -> visibleSubjectOpacity.owner.layer.paintedMask?.subject?.let { prior ->
            if (visibleSubjectOpacity.after) {
                prior.copy(opacity = visibleSubjectOpacity.settings, refinement = visibleSubjectOpacity.refinement)
            } else prior
        }
        else -> subjectResult?.takeIf { subjectView == ProSubjectPreview.AFTER && it.guidance == subjectGuidance }
    }
    fun subjectLayer(frame: ProSubjectFrame, matte: ProSubjectMatte?): ProLayer {
        val original = frame.owner.layer
        val mask = original.paintedMask ?: ProPaintedMask(
            frame.maskId, frame.basis.layerId, frame.basis.placementId, frame.basis.source
        )
        return original.copy(paintedMask = mask.copy(enabled = matte != null, subject = matte))
    }
    val subjectRenderLayer = remember(visibleSubjectFrame, shownMatte) {
        visibleSubjectFrame?.let { subjectLayer(it, shownMatte) }
    }
    val subjectPreviewReady = subjectRenderLayer != null && subjectDisplayed === subjectRenderLayer
    fun openSubjectOpacity(frame: ProSubjectFrame, refining: Boolean = false) {
        if (frame !== visibleSubjectFrame || !ownsDocumentDeck() || !ownsLayerEdit(frame.owner) ||
            !subjectPreviewReady || subjectTask != null || subjectStroke != null || liquifyState.showLiquify ||
            subjectOutline != null || subjectDefringe != null || subjectOpacityEdit != null ||
            subjectBackgroundLayerId != null || hasUnappliedSubjectGuides()) return
        val painted = frame.owner.layer.paintedMask ?: return
        val subject = painted.subject?.takeIf {
            painted.enabled && it.atNativeResolution && (refining || it.mask.hasFractionalCoverage)
        } ?: return
        subjectOpacityEdit = ProSubjectOpacityEdit(frame.owner, subject.opacity,
            refining = refining, refinement = subject.refinement)
    }

    suspend fun canPublishSubjectSettings(
        document: ProDocument, matte: ProSubjectMatte, ownsEdit: () -> Boolean
    ): Boolean {
        if (!ownsEdit()) return false
        if (!matte.usesExtendedCoverage) return true
        val fits = try {
            withContext(Dispatchers.Default) {
                val worker = currentCoroutineContext()
                ProStore.encode(document) { worker.ensureActive() }
            }
            true
        } catch (_: IllegalArgumentException) { false }
        if (!ownsEdit()) return false
        if (!fits) notice = "These edge settings exceed the editable project limit. Your mask is unchanged."
        return fits
    }

    fun onSubjectOpacityEvent(edit: ProSubjectOpacityEdit, event: ProSubjectOpacityEvent) {
        val current = subjectOpacityEdit?.takeIf { it.token === edit.token } ?: return
        if (event == ProSubjectOpacityEvent.Cancel) {
            cancelSubjectTask()
            subjectOpacityEdit = null
            return
        }
        if (subjectTask != null || visibleSubjectOpacity?.owner !== current.owner ||
            !ownsDocumentDeck() || !ownsLayerEdit(current.owner)) return
        when (event) {
            is ProSubjectOpacityEvent.Preview -> subjectOpacityEdit = current.copy(after = event.after)
            is ProSubjectOpacityEvent.Amount -> if (!current.refining) {
                subjectOpacityEdit = current.copy(
                    settings = event.percent.takeIf { it != 0 }?.let(::ProSubjectOpacity), after = true
                )
            }
            ProSubjectOpacityEvent.Apply -> {
                if (current !== edit || !edit.after || !subjectPreviewReady) return
                val layer = edit.owner.layer
                val painted = layer.paintedMask ?: return
                val matte = painted.subject ?: return
                if (matte.opacity == edit.settings && matte.refinement == edit.refinement) return
                val token = Any()
                subjectTask = token
                subjectJob = scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            val job = currentCoroutineContext()
                            ProMaskSource.snapshot(context, Uri.parse(layer.uri), painted.source) {
                                job.ensureActive()
                            }.use { job.ensureActive() }
                        }
                        val adjusted = matte.copy(opacity = edit.settings, refinement = edit.refinement)
                        val revised = layer.copy(paintedMask = painted.copy(subject = adjusted))
                        val next = withEditedLayer(edit.owner, revised)
                        if (!canPublishSubjectSettings(next, adjusted) {
                            subjectTask === token && subjectOpacityEdit === edit &&
                                section == ProSection.SUBJECT && ownsLayerEdit(edit.owner)
                        }) return@launch
                        if (commit(next)) {
                            subjectOpacityEdit = null
                            notice = when {
                                edit.refining && edit.refinement == null -> "Matte refinement cleared."
                                edit.refining -> "Matte refined."
                                edit.settings == null -> "Detail opacity reset."
                                else -> "Translucent detail updated."
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        if (subjectTask === token && subjectOpacityEdit === edit && ownsLayerEdit(edit.owner)) {
                            notice = "The original photo could not be verified. The current layer is unchanged."
                        }
                    } finally {
                        if (subjectTask === token) {
                            subjectTask = null
                            subjectJob = null
                        }
                    }
                }
            }
            ProSubjectOpacityEvent.Cancel -> Unit
        }
    }

    fun openSubjectDefringe(frame: ProSubjectFrame) {
        if (frame !== visibleSubjectFrame || !ownsLayerEdit(frame.owner) || !subjectPreviewReady ||
            subjectTask != null || subjectStroke != null || liquifyState.showLiquify || subjectOutline != null ||
            subjectOpacityEdit != null) return
        if (hasUnappliedSubjectGuides()) {
            notice = "Apply or clear the current subject guides before cleaning the edge."
            return
        }
        val painted = frame.owner.layer.paintedMask ?: return
        val subject = painted.subject?.takeIf { painted.enabled && it.atNativeResolution } ?: return
        subjectDefringe = ProSubjectDefringeEdit(frame.owner, subject.defringe ?: ProSubjectDefringe())
    }

    fun onSubjectDefringeEvent(edit: ProSubjectDefringeEdit, event: ProSubjectDefringeEvent) {
        val current = subjectDefringe?.takeIf { it.token === edit.token } ?: return
        if (event == ProSubjectDefringeEvent.Cancel) {
            cancelSubjectTask()
            subjectDefringe = null
            return
        }
        if (subjectTask != null || visibleSubjectDefringe?.owner !== current.owner ||
            !ownsDocumentDeck() || !ownsLayerEdit(current.owner)) return
        val settings = current.settings ?: ProSubjectDefringe()
        when (event) {
            is ProSubjectDefringeEvent.Preview -> subjectDefringe = current.copy(after = event.after)
            is ProSubjectDefringeEvent.Radius ->
                subjectDefringe = current.copy(settings = settings.copy(radiusPx = event.pixels), after = true)
            is ProSubjectDefringeEvent.Strength ->
                subjectDefringe = current.copy(settings = settings.copy(strength = event.percent), after = true)
            ProSubjectDefringeEvent.Remove -> subjectDefringe = current.copy(settings = null, after = true)
            ProSubjectDefringeEvent.Apply -> {
                if (current !== edit || !edit.after || !subjectPreviewReady) return
                val layer = edit.owner.layer
                val painted = layer.paintedMask ?: return
                val subject = painted.subject ?: return
                if (edit.settings == subject.defringe) return
                val token = Any()
                subjectTask = token
                subjectJob = scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            val job = currentCoroutineContext()
                            ProMaskSource.snapshot(context, Uri.parse(layer.uri), painted.source) {
                                job.ensureActive()
                            }.use { job.ensureActive() }
                        }
                        val adjusted = subject.copy(defringe = edit.settings)
                        val updated = layer.copy(paintedMask = painted.copy(subject = adjusted))
                        val next = withEditedLayer(edit.owner, updated)
                        if (!canPublishSubjectSettings(next, adjusted) {
                            subjectTask === token && subjectDefringe === edit &&
                                section == ProSection.SUBJECT && ownsLayerEdit(edit.owner)
                        }) return@launch
                        if (commit(next)) {
                            subjectDefringe = null
                            notice = if (edit.settings == null) "Edge cleanup removed." else "Subject edge cleaned."
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        if (subjectTask === token && subjectDefringe === edit && ownsLayerEdit(edit.owner)) {
                            notice = "The original photo could not be verified. The current layer is unchanged."
                        }
                    } finally {
                        if (subjectTask === token) {
                            subjectTask = null
                            subjectJob = null
                        }
                    }
                }
            }
            ProSubjectDefringeEvent.Cancel -> Unit
        }
    }

    fun ownsSubjectControls(layerId: String): Boolean =
        section == ProSection.SUBJECT && ownsDocumentDeck() && visibleSubjectFrame?.basis?.layerId == layerId &&
            visibleSubjectFrame === subjectFrame && subjectDefringe == null && subjectOpacityEdit == null &&
            subjectBackgroundLayerId == null

    fun mayEditSubject(layerId: String): Boolean = ownsSubjectControls(layerId) && subjectPreviewReady

    fun openSubjectBackground(layer: ProLayer) {
        if (!ownsDocumentDeck() || section != ProSection.SUBJECT || subjectTask != null ||
            subjectStroke != null || liquifyState.showLiquify || subjectDefringe != null || subjectOpacityEdit != null ||
            addPickerOwner != null) return
        if (hasUnappliedSubjectGuides()) {
            notice = "Apply or clear the current subject guides before changing its background."
            return
        }
        val cutout = ProSubjectBackground.cutoutState(layer) ?: return
        layerEditOwner(layer) ?: return
        subjectBackgroundLayerId = cutout.layerId
        subjectView = if (cutout.matteEnabled == false) ProSubjectPreview.BEFORE else ProSubjectPreview.AFTER
    }

    fun onSubjectBackgroundAction(layer: ProLayer, action: ProSubjectBackgroundAction) {
        val cutout = ProSubjectBackground.cutoutState(layer) ?: return
        val id = cutout.layerId
        if (section != ProSection.SUBJECT || subjectBackgroundLayerId != id || !ownsDocumentDeck() ||
            addPickerOwner != null) return
        val owner = layerEditOwner(layer) ?: return
        when (action) {
            ProSubjectBackgroundAction.Close -> subjectBackgroundLayerId = null
            ProSubjectBackgroundAction.Photo -> {
                if (ProSubjectBackground.target(owner.document, id)?.canSet == true) {
                    subjectBackgroundRequest = ProSubjectBackgroundRequest(owner, id, operationToken())
                }
            }
            is ProSubjectBackgroundAction.Solid ->
                commitSubjectBackground(ProSubjectBackground.solid(owner.document, id, action.color), id, "Background color set.")
            is ProSubjectBackgroundAction.Gradient -> commitSubjectBackground(
                ProSubjectBackground.gradient(owner.document, id, action.value), id, "Background gradient set."
            )
            ProSubjectBackgroundAction.Remove ->
                commitSubjectBackground(ProSubjectBackground.remove(owner.document, id), id, "Background layer removed.")
            is ProSubjectBackgroundAction.Cutout -> {
                if (cutout.matteEnabled != null) commitSubjectBackground(
                    ProSubjectBackground.cutout(owner.document, id, action.enabled), id,
                    if (action.enabled) "Subject cutout restored." else "Original photo shown."
                )
            }
        }
    }

    fun ownsSubjectOutline(request: ProSubjectOutlineRequest): Boolean {
        val target = request.owner
        return subjectOutline === request && target.document === latestDocument && target.history === history &&
            target.workId == saveTarget.workId && target.revision == contentRevision &&
            latestSession.ownerId == ownerId && latestSession.contentRevision <= contentRevision &&
            section == ProSection.SUBJECT && target.index == selected &&
            latestDocument.layers.getOrNull(selected) === target.layer && canEditLayer(selected) &&
            !busy && !exporting && pendingDeparture == null && !liquifyState.showLiquify
    }

    fun openSubjectOutline(layer: ProLayer) {
        if (subjectOpacityEdit != null) return
        if (!ownsDocumentDeck() || section != ProSection.SUBJECT || subjectTask != null) return
        if (hasUnappliedSubjectGuides()) {
            notice = "Apply or clear the current subject guides before using an outline."
            return
        }
        val target = layerEditOwner(layer) ?: return
        subjectOutlineResult = null
        subjectOutline = ProSubjectOutlineRequest(target)
    }

    LaunchedEffect(subjectOutline) {
        val request = subjectOutline ?: return@LaunchedEffect
        val guide = request.guideId ?: return@LaunchedEffect
        if (!ownsSubjectOutline(request)) return@LaunchedEffect
        val layerId = request.owner.layer.layerId ?: return@LaunchedEffect
        val result = try {
            withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                ProSubjectOutline.prepare(request.owner.document, layerId, guide, request.hideGuide) { job.ensureActive() }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            ProSubjectOutlineResult.Declined("There is not enough memory to prepare this outline.")
        } catch (_: Exception) {
            ProSubjectOutlineResult.Declined("This subject outline could not be prepared.")
        }
        if (ownsSubjectOutline(request)) subjectOutlineResult = request to result
    }

    fun applySubjectOutline(request: ProSubjectOutlineRequest) {
        if (!ownsSubjectOutline(request)) {
            subjectOutline = null
            notice = "The subject layer changed. Choose the outline again."
            return
        }
        val result = subjectOutlineResult?.takeIf { it.first === request }?.second as? ProSubjectOutlineResult.Ready ?: return
        if (!result.changed) return
        subjectOutline = null
        subjectOutlineResult = null
        if (ownsLayerEdit(request.owner) && commit(result.document)) {
            clearSubjectDraft()
            notice = "Linked outline mask applied."
        } else notice = "The subject layer changed. Choose the outline again."
    }

    fun changeSubjectHints(next: ProSubjectGuidance) {
        subjectStroke = null
        subjectGuidance = next
        subjectView = ProSubjectPreview.BEFORE
        subjectMessage = null
    }

    fun currentLiquifyBinding(layer: ProLayer?): ProLiquifyBinding? =
        liquifyState.liquifyBinding?.takeIf {
            liquifyState.showLiquify && section == ProSection.SUBJECT && it.workId == saveTarget.workId &&
                it.sourceRevision == sourceRevision && layer != null && it.layerId == layer.layerId &&
                it.placementId == layer.nativePlacementId && layer.liquify?.source?.let { source -> source == it.source } != false
        }

    fun ownsLiquifyArea(capture: ProLiquifyAreaCapture): Boolean =
        liquifyState.liquifyAreaCapture === capture && chrome && expanded && liquifyState.retextureEdit == null &&
            liquifyState.liquifyStrokeReview == null && ownsLayerEdit(capture.owner) &&
            currentLiquifyBinding(capture.owner.layer) === capture.binding

    fun chooseLiquifyArea(layer: ProLayer) {
        if (!ownsDocumentDeck() || liquifyState.retextureEdit != null || liquifyState.liquifyStroke != null || liquifyState.liquifyApplying != null) return
        val binding = currentLiquifyBinding(layer) ?: return
        val owner = layerEditOwner(layer) ?: return
        liquifyState.liquifyAreaCapture = ProLiquifyAreaCapture(owner, binding)
        liquifyState.liquifyMessage = null
    }

    fun addLiquifyAreaCorner(capture: ProLiquifyAreaCapture, point: BrushPoint, width: Int, height: Int) {
        if (!ownsLiquifyArea(capture)) return
        val sourcePoint = ProMath.canvasToImageNormalized(capture.owner.layer, width, height, point)
        if (sourcePoint == null) {
            liquifyState.liquifyMessage = "Place both corners inside the selected photo."
            return
        }
        val corner = ProMaskPoint(sourcePoint.x, sourcePoint.y)
        val first = capture.first
        if (first == null) {
            liquifyState.liquifyAreaCapture = capture.copy(first = corner)
            liquifyState.liquifyMessage = null
        } else {
            val area = ProLiquifyRegion.between(first, corner, capture.binding.source.size)
            if (area == null) {
                liquifyState.liquifyMessage = "Choose an opposite corner farther from the first."
                return
            }
            liquifyState.liquifyArea = capture.binding to area
            liquifyState.liquifyAreaCapture = null
            liquifyState.liquifyMessage = "Liquify will reshape inside the outlined area."
        }
    }

    val composingLiquifyAreaCapture = liquifyState.liquifyAreaCapture?.takeIf(::ownsLiquifyArea)
    LaunchedEffect(liquifyState.liquifyAreaCapture, composingLiquifyAreaCapture) {
        val capture = liquifyState.liquifyAreaCapture
        if (capture != null && !ownsLiquifyArea(capture)) {
            liquifyState.liquifyAreaCapture = null
            liquifyState.liquifyMessage = null
        }
    }

    fun openLiquifyStrokeReview(layer: ProLayer) {
        if (!ownsDocumentDeck() || liquifyState.liquifyStroke != null || liquifyState.liquifyStrokeReview != null || liquifyState.retextureEdit != null ||
            liquifyState.liquifyAreaCapture != null) return
        val original = layer.liquify?.takeIf { it.strokes.isNotEmpty() } ?: return
        val binding = currentLiquifyBinding(layer) ?: return
        val owner = layerEditOwner(layer) ?: return
        liquifyState.liquifyMessage = null
        liquifyState.liquifyStrokeReview = ProLiquifyStrokeReview(owner, binding, original)
    }

    fun ownsLiquifyStrokeReview(review: ProLiquifyStrokeReview): Boolean =
        liquifyState.liquifyStrokeReview === review && liquifyState.retextureEdit == null &&
            currentLiquifyBinding(review.owner.layer) === review.binding &&
            review.owner.layer.liquify === review.original && ownsLayerEdit(review.owner)

    fun removeLiquifyStroke(review: ProLiquifyStrokeReview, stroke: ProLiquifyStroke) {
        if (!ownsDocumentDeck() || !ownsLiquifyStrokeReview(review) ||
            review.original.strokes.none { it === stroke }) return
        liquifyState.liquifyMessage = null
        liquifyState.liquifyApplying = ProLiquifyApplication.Remove(review, review.original.withoutStroke(stroke))
    }

    fun ownsLiquifyStrengthEdit(edit: ProLiquifyStrengthEdit): Boolean =
        liquifyState.liquifyStrengthEdit === edit && chrome && expanded && ownsLiquifyStrokeReview(edit.review)

    fun openLiquifyStrength(review: ProLiquifyStrokeReview, stroke: ProLiquifyStroke) {
        if (!ownsDocumentDeck() || !ownsLiquifyStrokeReview(review) || liquifyState.liquifyStrengthEdit != null ||
            layerEditDraft != null || stroke.mode.paintsProtection || review.original.strokes.none { it === stroke }) return
        liquifyState.liquifyMessage = null
        liquifyState.liquifyStrengthEdit = ProLiquifyStrengthEdit(review, stroke)
    }

    fun adjustLiquifyStrength(edit: ProLiquifyStrengthEdit, strength: Int) {
        val current = liquifyState.liquifyStrengthEdit?.takeIf { it.token === edit.token } ?: return
        if (!ownsDocumentDeck() || !ownsLiquifyStrengthEdit(current) ||
            strength !in 1..100 || strength == current.strength) return
        val review = current.review
        val record = review.original.withStrokeStrength(current.stroke, strength)
        val draft = if (record === review.original) null
            else ProLayerEditDraft(review.owner, review.owner.layer.copy(liquify = record))
        layerEditDraft = draft
        liquifyState.liquifyStrengthEdit = current.copy(strength = strength, after = draft != null, draft = draft)
        liquifyState.liquifyMessage = null
    }

    fun compareLiquifyStrength(edit: ProLiquifyStrengthEdit, after: Boolean) {
        if (!ownsDocumentDeck() || !ownsLiquifyStrengthEdit(edit) || edit.after == after || edit.draft == null) return
        layerEditDraft = edit.draft.takeIf { after }
        liquifyState.liquifyStrengthEdit = edit.copy(after = after)
        liquifyState.liquifyMessage = null
    }

    fun applyLiquifyStrength(edit: ProLiquifyStrengthEdit) {
        if (!ownsDocumentDeck() || !ownsLiquifyStrengthEdit(edit) || !edit.after) return
        val draft = edit.draft?.takeIf { layerEditDraft === it } ?: return
        val frame = layerEditFrame?.takeIf { it.draft === draft } ?: return
        liquifyState.liquifyMessage = null
        liquifyState.liquifyApplying = ProLiquifyApplication.Strength(edit, frame)
    }

    val shownLiquifyStrength = liquifyState.liquifyStrengthEdit?.takeIf {
        ownsLiquifyStrengthEdit(it) || (liquifyState.liquifyApplying as? ProLiquifyApplication.Strength)?.edit === it
    }
    LaunchedEffect(liquifyState.liquifyStrengthEdit, shownLiquifyStrength) {
        if (liquifyState.liquifyStrengthEdit != null && shownLiquifyStrength == null) closeLiquifyStrengthEdit()
    }

    val visibleLiquifyOwner = currentLiquifyBinding(active)
    val activeProtection = active?.liquify?.takeIf {
        visibleLiquifyOwner != null && liquifyState.retextureEdit == null && liquifyState.showLiquifyProtection && it.hasProtection
    }
    fun ownsRetexture(edit: ProRetextureEdit): Boolean = liquifyState.retextureEdit === edit &&
        currentLiquifyBinding(edit.owner.layer) === edit.binding && ownsLayerEdit(edit.owner)

    val renderedRetexture = liquifyState.retextureEdit?.takeIf(::ownsRetexture)
    val readyRetexture = renderedRetexture?.let { material ->
        layerEditDraft?.takeIf { it.owner === material.owner && layerEditFrame?.draft === it }
    }

    LaunchedEffect(liquifyState.retextureEdit, renderedRetexture) {
        if (liquifyState.retextureEdit != null && renderedRetexture == null) closeRetexture()
    }

    fun openRetexture(layer: ProLayer) {
        if (!ownsDocumentDeck() || liquifyState.retextureEdit != null || liquifyState.liquifyStroke != null) return
        val owner = layerEditOwner(layer) ?: return
        val binding = currentLiquifyBinding(layer) ?: return
        liquifyState.retextureEdit = ProRetextureEdit(owner, binding, layer.liquify?.material ?: ProMaterialRetexture())
    }

    fun stageRetexture(edit: ProRetextureEdit, next: ProRetextureEdit) {
        if (!ownsRetexture(edit) || liquifyState.retextureApplying != null || next == edit) return
        liquifyState.retextureEdit = next
        liquifyState.retextureMessage = null
        if (next.before || !next.changed) {
            layerEditDraft = null
            return
        }
        val deformation = edit.owner.layer.liquify?.strokes.orEmpty()
        val material = next.retainedMaterial
        val record = if (deformation.isNotEmpty() || material != null) {
            ProLiquifyRecord(edit.binding.layerId, edit.binding.placementId, edit.binding.source, deformation, material)
        } else null
        layerEditDraft = ProLayerEditDraft(edit.owner, edit.owner.layer.copy(liquify = record))
    }

    fun beginRetexture(point: BrushPoint, width: Int, height: Int): Boolean {
        val edit = liquifyState.retextureEdit?.takeIf(::ownsRetexture) ?: return false
        if (edit.before || liquifyState.retextureApplying != null || liquifyState.retextureGesture != null) return false
        if (!edit.paints && !edit.material.hasCoverage) {
            liquifyState.retextureMessage = "Paint an area before using the texture eraser."
            return false
        }
        if (edit.material.coverage.strokes.size >= ProMaterialRetexture.MAX_STROKES) {
            liquifyState.retextureMessage = "This layer has reached its texture brush limit. Clear the area or apply this draft."
            return false
        }
        val pointOnLayer = ProMath.canvasToImageNormalized(edit.owner.layer, width, height, point) ?: return false
        liquifyState.retextureMessage = null
        liquifyState.retextureGesture = ProRetextureGesture(edit, width, height, listOf(ProMaskPoint(pointOnLayer.x, pointOnLayer.y)))
        return true
    }

    fun extendRetexture(point: BrushPoint) {
        val gesture = liquifyState.retextureGesture ?: return
        if (!ownsRetexture(gesture.edit)) {
            liquifyState.retextureGesture = null
            return
        }
        val hit = ProMath.canvasToImageNormalized(gesture.edit.owner.layer, gesture.width, gesture.height, point)
        if (hit == null) {
            liquifyState.retextureGesture = null
            liquifyState.retextureMessage = "Keep the texture brush inside the selected photo."
            return
        }
        val sample = ProMaskPoint(hit.x, hit.y)
        if (sample == gesture.points.last()) return
        if (gesture.points.size >= ProMaterialRetexture.MAX_STROKE_POINTS) {
            liquifyState.retextureGesture = null
            liquifyState.retextureMessage = "Use a shorter texture stroke."
            return
        }
        liquifyState.retextureGesture = gesture.copy(points = gesture.points + sample)
    }

    fun finishRetexture(cancel: Boolean) {
        val gesture = liquifyState.retextureGesture ?: return
        liquifyState.retextureGesture = null
        val edit = gesture.edit
        if (cancel || !ownsRetexture(edit)) return
        val count = edit.material.pointCount + gesture.points.size
        val prior = edit.owner.layer.liquify?.material?.pointCount ?: 0
        val other = ProLiquifyRecord.materialPointCount(edit.owner.document) - prior
        if (count > ProMaterialRetexture.MAX_POINTS || other + count > ProMaterialRetexture.MAX_DOCUMENT_POINTS) {
            liquifyState.retextureMessage = "Texture brush points reached the project limit. Clear an area to continue."
            return
        }
        stageRetexture(edit, edit.copy(material = edit.material.addStroke(gesture.points, edit.radius, edit.paints)))
    }

    fun onRetextureAction(edit: ProRetextureEdit, action: ProRetextureAction) {
        if (!ownsDocumentDeck() || !ownsRetexture(edit) || liquifyState.retextureApplying != null) return
        if (liquifyState.retextureGesture != null && action != ProRetextureAction.CANCEL) return
        when (action) {
            ProRetextureAction.CANCEL -> closeRetexture()
            ProRetextureAction.COMPARE -> stageRetexture(edit, edit.copy(before = !edit.before))
            ProRetextureAction.CLEAR -> stageRetexture(edit, edit.copy(before = false,
                material = edit.material.copy(coverage = ProMaskCoverage(), baseRegion = null)))
            ProRetextureAction.FILL_AREA -> {
                val area = liquifyState.liquifyArea?.takeIf { it.first === edit.binding }?.second
                if (area != null && !edit.before) {
                    stageRetexture(edit, edit.copy(material = edit.material.copy(baseRegion = area)))
                }
            }
            ProRetextureAction.APPLY -> {
                val ready = layerEditDraft?.takeIf { it.owner === edit.owner && layerEditFrame?.draft === it }
                if (!edit.before && ready != null) liquifyState.retextureApplying = ProRetextureApplication(edit, ready)
            }
        }
    }

    LaunchedEffect(liquifyState.retextureApplying) {
        val application = liquifyState.retextureApplying ?: return@LaunchedEffect
        val edit = application.edit
        try {
            withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                ProMaskSource.snapshot(context, Uri.parse(edit.owner.layer.uri), edit.binding.source) {
                    job.ensureActive()
                }.use { job.ensureActive() }
            }
            if (liquifyState.retextureApplying === application && layerEditDraft === application.draft && ownsRetexture(edit)) {
                val captured = layerEditFrame?.takeIf { it.draft === application.draft }
                if (commit(withEditedLayer(edit.owner, application.draft.layer))) {
                    captured?.let { preview = it.bitmap }
                    closeRetexture()
                    notice = "Texture applied."
                } else liquifyState.retextureMessage = "This texture could not be applied to the current work."
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (liquifyState.retextureApplying === application && ownsRetexture(edit)) {
                liquifyState.retextureMessage = "Could not verify the original photo. The texture draft is still open."
            }
        } finally {
            if (liquifyState.retextureApplying === application) liquifyState.retextureApplying = null
        }
    }

    LaunchedEffect(activeProtection, visibleLiquifyOwner) {
        liquifyState.liquifyProtectionPreview = null
        val record = activeProtection ?: return@LaunchedEffect
        val owner = visibleLiquifyOwner ?: return@LaunchedEffect
        var scratch: Bitmap? = null
        try {
            withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                val mesh = ProLiquifyWarp.create(record) { job.ensureActive() }.frozenMesh()
                job.ensureActive()
                scratch = mesh?.let(ProLiquifyFreezeOverlay::bitmap)
            }
            val visible = scratch
            val current = latestDocument.layers.getOrNull(selected)
            if (visible != null && liquifyState.showLiquifyProtection && currentLiquifyBinding(current) === owner &&
                current?.liquify == record) {
                liquifyState.liquifyProtectionPreview = ProLiquifyProtectionPreview(record, owner, visible)
                scratch = null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            if (currentLiquifyBinding(latestDocument.layers.getOrNull(selected)) === owner) {
                liquifyState.liquifyMessage = "There is not enough memory to display the freeze mask."
            }
        } finally { scratch?.recycle() }
    }

    fun openLiquify(layer: ProLayer) {
        if (subjectOpacityEdit != null) return
        if (!ownsDocumentDeck() || section != ProSection.SUBJECT || !layer.visible || layer.opacity <= 0f) return
        if (hasUnappliedSubjectGuides()) {
            notice = "Apply or clear the subject guides before opening Liquify."
            return
        }
        if (!ProLiquifyRecord.supports(layer)) {
            notice = "Liquify needs a photo up to 3 megapixels with its original crop and no masks or repair strokes."
            return
        }
        val owner = layerEditOwner(layer) ?: return
        clearSubjectDraft()
        liquifyState.showLiquify = true
        liquifyState.showLiquifyProtection = true
        liquifyState.liquifyOpening = owner
        liquifyState.liquifyMessage = null
        notice = ""
    }

    fun beginLiquify(layer: ProLayer?, point: BrushPoint, width: Int, height: Int): Boolean {
        if (layer == null || !layer.visible || layer.opacity <= 0f ||
            liquifyState.liquifyStroke != null || liquifyState.liquifyStrokeReview != null || liquifyState.liquifyAreaCapture != null) return false
        val binding = currentLiquifyBinding(layer) ?: return false
        val owner = layerEditOwner(layer) ?: return false
        if (layer.liquify?.strokes.orEmpty().size >= ProLiquifyRecord.MAX_STROKES) {
            liquifyState.liquifyMessage = "This photo is full. Undo or clear a Liquify stroke."
            return false
        }
        val sample = ProMath.canvasToImageNormalized(layer, width, height, point) ?: return false
        val region = liquifyState.liquifyArea?.takeIf { it.first === binding && !liquifyState.liquifyBrush.mode.paintsProtection }?.second
        if (region != null) {
            val x = sample.x * binding.source.size.width
            val y = sample.y * binding.source.size.height
            if (x < region.left || x > region.right || y < region.top || y > region.bottom) {
                liquifyState.liquifyMessage = "Start the brush inside the outlined Liquify area."
                return false
            }
        }
        liquifyState.liquifyMessage = null
        liquifyState.liquifyStroke = ProLiquifyDraft(owner, binding, liquifyState.liquifyBrush, width, height,
            listOf(ProMaskPoint(sample.x, sample.y)), region)
        return true
    }

    fun extendLiquify(point: BrushPoint) {
        val draft = liquifyState.liquifyStroke ?: return
        if (currentLiquifyBinding(draft.owner.layer) !== draft.binding || !ownsLayerEdit(draft.owner)) {
            liquifyState.liquifyStroke = null
            return
        }
        val sample = ProMath.canvasToImageNormalized(draft.owner.layer, draft.width, draft.height, point)
        if (sample == null) {
            liquifyState.liquifyStroke = null
            liquifyState.liquifyMessage = if (!draft.brush.mode.usesSinglePoint)
                "Keep the ${draft.brush.mode.label.lowercase()} stroke inside the selected photo."
                else "Keep the brush inside the selected photo."
            return
        }
        val picked = ProMaskPoint(sample.x, sample.y)
        if (picked == draft.points.last()) return
        if (draft.points.size == ProLiquifyStroke.MAX_POINTS) {
            liquifyState.liquifyStroke = null
            liquifyState.liquifyMessage = if (!draft.brush.mode.usesSinglePoint)
                "This ${draft.brush.mode.label.lowercase()} stroke is too long. Try two shorter drags."
                else "This Liquify stroke is too long. Try two shorter drags."
            return
        }
        liquifyState.liquifyStroke = draft.copy(points = draft.points + picked)
    }

    fun finishLiquify(cancel: Boolean) {
        val draft = liquifyState.liquifyStroke ?: return
        liquifyState.liquifyStroke = null
        val owner = draft.owner
        val mode = draft.brush.mode
        if (cancel || (!mode.usesSinglePoint && draft.points.size < 2) || !ownsLayerEdit(owner) ||
            currentLiquifyBinding(owner.layer) !== draft.binding) return
        val stroke = ProLiquifyStroke(java.util.UUID.randomUUID().toString(), draft.brush.radius,
            if (mode.paintsProtection) 100 else draft.brush.strength, draft.points, mode, draft.region)
        if (ProLiquifyRecord.pointCount(owner.document) + stroke.points.size > ProLiquifyRecord.MAX_DOCUMENT_POINTS) {
            liquifyState.liquifyMessage = "This project is full. Clear a Liquify stroke before adding another."
            return
        }
        val record = try {
            ProLiquifyRecord(draft.binding.layerId, draft.binding.placementId, draft.binding.source,
                owner.layer.liquify?.strokes.orEmpty() + stroke, owner.layer.liquify?.material)
        } catch (_: IllegalArgumentException) {
            liquifyState.liquifyMessage = if (!mode.usesSinglePoint)
                "This ${mode.label.lowercase()} exceeds the warp limit. Try a shorter drag or a wider brush."
                else "This Liquify stroke exceeds the limit. Try a shorter stroke or a wider brush."
            return
        }
        liquifyState.liquifyApplying = ProLiquifyApplication.Add(draft, record)
    }

    ProLiquifySourceEffects(context, liquifyState,
        onOpened = { owner, source ->
            val layer = owner.layer
            if (liquifyState.liquifyOpening === owner && liquifyState.showLiquify && section == ProSection.SUBJECT && ownsLayerEdit(owner)) {
                if (source.size == layer.sourceSize) {
                    liquifyState.liquifyBinding = ProLiquifyBinding(requireNotNull(layer.layerId),
                        requireNotNull(layer.nativePlacementId), saveTarget.workId, sourceRevision, source)
                } else liquifyState.liquifyMessage = "The original photo dimensions changed."
            }
        },
        onApplied = { apply, changes ->
            val layer = apply.owner.layer
            val ownsApplication = when (apply) {
                is ProLiquifyApplication.Add -> true
                is ProLiquifyApplication.Remove -> ownsLiquifyStrokeReview(apply.review)
                is ProLiquifyApplication.Strength -> ownsLiquifyStrengthEdit(apply.edit) && apply.edit.after &&
                    layerEditDraft === apply.frame.draft && layerEditFrame === apply.frame
            }
            if (currentLiquifyBinding(layer) === apply.binding && ownsLayerEdit(apply.owner) && ownsApplication) {
                if (!changes) liquifyState.liquifyMessage = "This brush did not change Liquify here."
                else if (commit(withEditedLayer(apply.owner, layer.copy(liquify = apply.record)))) {
                    when (apply) {
                        is ProLiquifyApplication.Add -> notice = "Liquify stroke applied."
                        is ProLiquifyApplication.Remove -> {
                            closeLiquifyStrokeReview()
                            notice = "Liquify stroke removed. Undo restores it."
                        }
                        is ProLiquifyApplication.Strength -> {
                            preview = apply.frame.bitmap
                            closeLiquifyStrokeReview()
                            notice = "Liquify strength updated."
                        }
                    }
                }
            }
        }
    )

    fun clearLiquify(layer: ProLayer) {
        if (!ownsDocumentDeck() || currentLiquifyBinding(layer) == null) return
        val record = layer.liquify?.takeIf { it.strokes.isNotEmpty() } ?: return
        val owner = layerEditOwner(layer) ?: return
        val kept = record.material?.let {
            ProLiquifyRecord(record.layerId, record.placementId, record.source, emptyList(), it)
        }
        if (commit(withEditedLayer(owner, layer.copy(liquify = kept)))) notice = "Liquify strokes cleared."
    }

    fun startSubjectStroke(point: BrushPoint, width: Int, height: Int): Boolean {
        val frame = visibleSubjectFrame ?: return false
        val current = subjectGuidance ?: return false
        if (!mayEditSubject(frame.basis.layerId) || subjectTask != null || subjectStroke != null) return false
        if (current.hints.size >= ProSubjectGuidance.MAX_HINTS ||
            current.hints.sumOf { it.points.size } >= ProSubjectGuidance.MAX_POINTS) {
            subjectMessage = "Remove a guide before adding more."
            return false
        }
        val projection = ProRaster.maskPreviewProjection(frame.owner.layer, width, height)
        val sample = projection.pointAt(point.x * width, point.y * height) ?: return false
        subjectView = ProSubjectPreview.BEFORE
        subjectStroke = ProSubjectGuideStroke(frame, current, projection, width, height, subjectHint, listOf(sample))
        return true
    }

    fun extendSubjectStroke(point: BrushPoint) {
        val draft = subjectStroke ?: return
        val guide = subjectGuidance ?: return
        if (!ownsLayerEdit(draft.frame.owner) || draft.frame !== subjectFrame ||
            guide !== draft.startingGuidance || draft.kind != subjectHint) {
            subjectStroke = null
            return
        }
        val sample = draft.projection.pointAt(point.x * draft.width, point.y * draft.height) ?: return
        if (sample == draft.points.last()) return
        if (guide.hints.sumOf { it.points.size } + draft.points.size >= ProSubjectGuidance.MAX_POINTS) {
            subjectStroke = null
            subjectMessage = "This guide is too long. Paint a shorter stroke."
        } else subjectStroke = draft.copy(points = draft.points + sample)
    }

    fun finishSubjectStroke(cancel: Boolean) {
        val draft = subjectStroke ?: return
        subjectStroke = null
        if (cancel || section != ProSection.SUBJECT || subjectFrame !== draft.frame ||
            !ownsLayerEdit(draft.frame.owner) || subjectGuidance !== draft.startingGuidance ||
            draft.kind != subjectHint) return
        val added = draft.startingGuidance.append(ProSubjectHint(java.util.UUID.randomUUID().toString(),
            draft.kind, draft.points, SUBJECT_GUIDE_RADIUS)) ?: return
        changeSubjectHints(added)
    }

    fun ownsSubjectTask(frame: ProSubjectFrame, token: Any): Boolean =
        subjectTask === token && subjectFrame === frame && section == ProSection.SUBJECT && ownsLayerEdit(frame.owner)

    fun runSubject(layerId: String) {
        val frame = visibleSubjectFrame ?: return
        val guides = subjectGuidance ?: return
        if (!mayEditSubject(layerId) || subjectTask != null || subjectStroke != null ||
            guides.hints.map { it.kind }.toSet().size < 2) return
        val token = Any()
        subjectTask = token
        subjectMessage = null
        subjectJob = scope.launch {
            try {
                val proxyResult = withContext(Dispatchers.Default) {
                    val job = currentCoroutineContext()
                    ProSubjectExtraction.solve(guides, frame.basis, frame.size, frame.pixels) { job.ensureActive() }
                }
                val nativeSize = frame.basis.source.size
                val result = if (proxyResult is ProSubjectResult.Extracted &&
                    frame.size != nativeSize && ProSubjectNativeWire.supports(nativeSize)) {
                    val nativeMask = withContext(Dispatchers.IO) {
                        val job = currentCoroutineContext()
                        ProMaskSource.snapshot(context, frame.owner.layer, frame.basis.source) {
                            job.ensureActive()
                        }.use { snapshot ->
                            snapshot.requireOrdinarySdrColor { job.ensureActive() }
                            val opened = snapshot.decode(ProSubjectNativeWire.MAX_EDGE, ProSubjectNativeWire.MAX_PIXELS) {
                                job.ensureActive()
                            }
                            val image = opened.bitmap
                            try {
                                require(image.width == nativeSize.width && image.height == nativeSize.height)
                                withContext(Dispatchers.Default) {
                                    val worker = currentCoroutineContext()
                                    val coverage = ProSubjectNativeCoverage.lift(guides, proxyResult.mask, frame.pixels,
                                        readOriginalRow = { row, pixels ->
                                            image.getPixels(pixels, 0, nativeSize.width, 0, row, nativeSize.width, 1)
                                        }) { worker.ensureActive() }
                                    ProSubjectMask.restoreExtended(frame.basis, nativeSize, coverage)
                                }
                            } finally {
                                image.recycle()
                            }
                        }
                    }
                    ProSubjectResult.Extracted(nativeMask)
                } else proxyResult
                if (!ownsSubjectTask(frame, token) || subjectGuidance !== guides) return@launch
                when (result) {
                    is ProSubjectResult.Extracted -> {
                        val previousDetail = frame.owner.layer.paintedMask?.subject?.opacity?.takeIf {
                            result.mask.sampleSize == frame.basis.source.size && result.mask.hasFractionalCoverage
                        }
                        subjectResult = ProSubjectMatte(result.mask, guides, opacity = previousDetail)
                        subjectView = ProSubjectPreview.AFTER
                    }
                    ProSubjectResult.KeepHintRequired -> subjectMessage = "Paint a Keep guide on the subject."
                    ProSubjectResult.RemoveHintRequired -> subjectMessage = "Paint a Remove guide on the background."
                    ProSubjectResult.SourceChanged -> subjectMessage = "The photo changed. Reopen its original source."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                if (ownsSubjectTask(frame, token)) subjectMessage = "There is not enough memory to preview the cutout."
            } catch (_: Exception) {
                if (ownsSubjectTask(frame, token)) subjectMessage = "The cutout could not be generated. Your guides are still here."
            } finally {
                if (subjectTask === token) {
                    subjectTask = null
                    subjectJob = null
                }
            }
        }
    }

    fun applySubject(layerId: String) {
        val frame = visibleSubjectFrame ?: return
        val matte = subjectResult?.takeIf { it.guidance == subjectGuidance && it.atNativeResolution } ?: return
        if (!mayEditSubject(layerId) || subjectTask != null || subjectStroke != null) return
        val token = Any()
        subjectTask = token
        subjectJob = scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    ProMaskSource.verify(context, frame.owner.layer, frame.basis.source) { job.ensureActive() }
                }
                if (!ownsSubjectTask(frame, token) || subjectResult !== matte || subjectGuidance != matte.guidance) {
                    return@launch
                }
                val previousCleanup = frame.owner.layer.paintedMask?.subject?.defringe
                val next = withEditedLayer(frame.owner, subjectLayer(frame, matte.copy(defringe = previousCleanup)))
                if (matte.usesExtendedCoverage && next != frame.owner.document) {
                    try {
                        withContext(Dispatchers.Default) {
                            val worker = currentCoroutineContext()
                            ProStore.encode(next) { worker.ensureActive() }
                        }
                    } catch (_: IllegalArgumentException) {
                        if (ownsSubjectTask(frame, token)) {
                            subjectMessage = "This cutout exceeds the editable project limit. Your current layer is unchanged."
                        }
                        return@launch
                    }
                    if (!ownsSubjectTask(frame, token) || subjectResult !== matte || subjectGuidance != matte.guidance) {
                        return@launch
                    }
                }
                if (next == frame.owner.document || commit(next)) {
                    subjectTask = null
                    subjectJob = null
                    clearSubjectDraft()
                    selectTool(ProSection.MASK)
                    maskTarget = ProEditableMaskTarget.MASK
                    notice = "Subject cutout applied. Paint its mask to refine the edges."
                } else subjectMessage = "This project has reached its editable mask limit."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                if (ownsSubjectTask(frame, token)) subjectMessage = "There is not enough memory to apply the cutout."
            } catch (_: Exception) {
                if (ownsSubjectTask(frame, token)) subjectMessage = "The original photo could not be verified. The current layer is unchanged."
            } finally {
                if (subjectTask === token) {
                    subjectTask = null
                    subjectJob = null
                }
            }
        }
    }

    val shownColorRangeFrame = colorRangeFrame?.takeIf {
        it.owner === colorRangeOwner && (ownsColorRange(it) || colorRangeApplying?.frame === it)
    }
    val shownColorRange = colorRangePreview?.takeIf {
        it.frame === shownColorRangeFrame && it.coverage.settings == colorRangeSettings &&
            it.coverage.picks == colorRangePicks
    }
    val sampledLayer = remember(shownColorRangeFrame, shownColorRange, colorRangeOverlay) {
        shownColorRangeFrame?.let {
            colorRangeLayer(it, shownColorRange?.coverage, enabled = !colorRangeOverlay && shownColorRange != null)
        }
    }
    val renderDocument = remember(document, ordinaryLayerEdit, visibleGroupEdit, visibleGroupDensity,
        visibleGroupStroke, visibleGroupFilter, visibleSubjectFrame, subjectRenderLayer, shownColorRangeFrame, sampledLayer) {
        val tree = when {
            visibleGroupEdit != null -> {
                val (target, opacity) = visibleGroupEdit
                document.layerTree?.groupOpacity(target.id, opacity)
            }
            visibleGroupStroke != null -> visibleGroupStroke.maskedGroup()?.let { mask ->
                document.layerTree?.groupMask(visibleGroupStroke.owner.id, mask)
            }
            visibleGroupDensity != null -> {
                val (target, density) = visibleGroupDensity
                val group = document.layerTree?.node(target.id) as? ProLayerNode.Group
                group?.mask?.let { document.layerTree?.groupMask(target.id, it.copy(density = density)) }
            }
            else -> null
        }
        when {
            visibleGroupFilter != null -> visibleGroupFilter
            tree != null -> document.withLayerTree(tree)
            visibleSubjectFrame != null && subjectRenderLayer != null ->
                withEditedLayer(visibleSubjectFrame.owner, subjectRenderLayer)
            shownColorRangeFrame != null && sampledLayer != null ->
                withEditedLayer(shownColorRangeFrame.owner, sampledLayer)
            ordinaryLayerEdit != null -> ordinaryLayerEdit.previewDocument
                ?: withEditedLayer(ordinaryLayerEdit.owner, ordinaryLayerEdit.layer)
            else -> document
        }
    }
    val pristine = remember(renderDocument) {
        renderDocument.layers.none { layer ->
            layer.visible && layer.opacity > 0f && when (layer.kind) {
                ProLayerKind.DRAWING -> layer.edits.creative.strokes.isNotEmpty()
                ProLayerKind.ADJUSTMENT -> layer.effect != ProPixelEffect.NONE || layer.edits.grade != Grade()
                else -> true
            }
        }
    }
    val artboardSize = remember(document.canvasAspectRatio, previewEdge, maxPreviewPixels) {
        ProMath.dimensions(document, previewEdge, maxPreviewPixels)
    }
    val inspectedEffectEditor = active?.let { layer ->
        effectMaskEditor?.takeIf {
            chrome && expanded && !showingFinishedOutput && ownsEffectMaskEditor(it, layer)
        }
    }
    var effectMaskView by remember(inspectedEffectEditor) { mutableStateOf(ProEditableMaskView.COMPOSITE) }
    val inspectedEffect = active?.takeIf { inspectedEffectEditor != null }?.let(::selectedEffectOn)
    val linkedMaskLayer = active?.takeIf {
        section == ProSection.MASK && chrome && expanded && !showingFinishedOutput &&
            activeGroup == null && it.compoundMask != null
    }
    var linkedMaskView by remember(ownerId, saveTarget.workId, contentRevision, sourceRevision, linkedMaskLayer, artboardSize) {
        mutableStateOf(ProEditableMaskView.COMPOSITE)
    }
    fun ownsLinkedMaskInspection(layer: ProLayer): Boolean =
        ownsDocumentDeck() && section == ProSection.MASK && activeGroupId == null &&
            linkedMaskLayer === layer && latestDocument.layers.getOrNull(selected) === layer

    val maskCompositeStamp = if (inspectedEffectEditor != null || linkedMaskLayer != null) {
        ProMaskCompositeStamp(saveTarget.workId, contentRevision, sourceRevision, artboardSize)
    } else null
    var displayedMaskComposite by remember { mutableStateOf<ProMaskCompositeStamp?>(null) }
    val inspectingLinkedView = linkedMaskView
    val linkedMaskInspection = rememberProCoverageInspection(
        linkedMaskLayer?.takeIf { inspectingLinkedView != ProEditableMaskView.OVERLAY ||
            displayedMaskComposite == maskCompositeStamp },
        inspectingLinkedView, artboardSize, ProCompoundMaskRaster::linkedMaskPreview
    ) {
        if (linkedMaskLayer != null && ownsLinkedMaskInspection(linkedMaskLayer) &&
            linkedMaskView == inspectingLinkedView) {
            notice = "This linked mask view could not be displayed."
            linkedMaskView = ProEditableMaskView.COMPOSITE
        }
    }
    val inspectingEffectView = if (shownColorRangeRefinement?.target is ProColorRangeRefinementTarget.Filter) {
        ProEditableMaskView.COMPOSITE
    } else effectMaskView
    val effectMaskInspection = rememberProEffectMaskInspection(inspectedEffectEditor, active, inspectedEffect,
        inspectingEffectView, maskCompositeStamp?.takeIf {
            inspectingEffectView != ProEditableMaskView.OVERLAY || displayedMaskComposite == it
        }) { staleOwner, failedEffect ->
        if (active != null && inspectedEffectEditor != null && inspectedEffectEditor === staleOwner &&
            effectMaskView == inspectingEffectView && ownsDocumentDeck() &&
            ownsEffectMaskEditor(inspectedEffectEditor, active) && selectedEffectOn(active) === failedEffect) {
            notice = "This effect mask view could not be displayed."
            effectMaskView = ProEditableMaskView.COMPOSITE
        }
    }
    val inspectedGroup = activeGroup?.takeIf {
        section == ProSection.MASK && chrome && expanded && !showingFinishedOutput &&
            groupMaskView != ProEditableMaskView.COMPOSITE && it.mask?.enabled == true
    }
    val inspectedGroupMask = inspectedGroup?.let { selectedGroup ->
        val mask = (renderDocument.layerTree?.node(selectedGroup.id) as? ProLayerNode.Group)?.mask
        mask?.takeIf { it.id == selectedGroup.mask?.id && it.enabled }
    }
    val inspectingGroupMode = groupMaskView
    val groupMaskInspection = rememberProGroupMaskInspection(inspectedGroupMask, inspectingGroupMode, artboardSize) {
        if (inspectedGroup != null && !finishedOutput && ownsDocumentDeck() &&
            activeGroupId == inspectedGroup.id && groupMaskView == inspectingGroupMode &&
            latestDocument.layerTree?.node(inspectedGroup.id) === inspectedGroup) {
            notice = "There is not enough memory to inspect this group mask."
            groupMaskView = ProEditableMaskView.COMPOSITE
        }
    }
    val groupFilterView = shownGroupFilter?.view ?: ProEditableMaskView.COMPOSITE
    val inspectedGroupFilterMask = shownGroupFilter?.mask(renderDocument)
    val groupFilterInspection = rememberProGroupMaskInspection(inspectedGroupFilterMask,
        groupFilterView, artboardSize) {
        if (shownGroupFilter != null && ownsGroupFilterEditor(shownGroupFilter) &&
            shownGroupFilter.view == groupFilterView) {
            shownGroupFilter.view = ProEditableMaskView.COMPOSITE
            notice = "There is not enough memory to inspect this effect mask."
        }
    }
    val selectionForRefinement = compoundSelection?.takeIf {
        it.operations.isNotEmpty() && (!it.hasCoverageCombinations || it.canRefineCoverage)
    }
    val composedRefinementEpoch = refinementEpoch
    val nativeArtboardSize = ProMath.intendedCanvasSize(document)
    val authoredArtboard = nativeArtboardSize.takeIf { it.edge <= ProMath.MAX_EXPORT_EDGE }
    val refinementTarget = active?.layerId?.let { id ->
        if (section != ProSection.SELECT || !showRefinement || selectionForRefinement == null || authoredArtboard == null) null
        else ProSelectionRefinementTarget(ownerId, saveTarget.workId, id, contentRevision, composedRefinementEpoch,
            authoredArtboard, sourceRevision)
    }
    val ownedRefinementPreview = refinementPreview?.takeIf {
        it.owner == refinementTarget && it.original === selectionForRefinement && it.spec == refinementSpec
    }
    val visibleCompound = (ownedRefinementPreview?.recipe ?: compoundSelection)?.takeIf {
        section == ProSection.SELECT && it.operations.isNotEmpty() && !showingFinishedOutput
    }
    var coveragePreview by remember { mutableStateOf<Pair<ProCompoundSelection, Bitmap>?>(null) }

    fun ownsRefinement(target: ProSelectionRefinementTarget): Boolean =
        ownsDocumentDeck() && section == ProSection.SELECT && showRefinement && !showSavedSelections &&
            target == refinementTarget && target.selectionRevision == refinementEpoch &&
            selectionForRefinement != null && selectionForRefinement === compoundSelection

    LaunchedEffect(visibleCompound, artboardSize) {
        coveragePreview = null
        if (visibleCompound == null) return@LaunchedEffect
        var unowned: Bitmap? = null
        try {
            val image = withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                ProCompoundMaskRaster.selectionPreview(visibleCompound, artboardSize.first, artboardSize.second) {
                    job.ensureActive()
                }.also { unowned = it }
            }
            currentCoroutineContext().ensureActive()
            coveragePreview = visibleCompound to image
            unowned = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            if (refinementPreview?.recipe === visibleCompound) refinementPreview = null
            notice = "There is not enough memory to preview the combined selection."
        } finally { unowned?.recycle() }
    }
    val maskInspection = active?.paintedMask?.takeIf {
        section == ProSection.MASK && maskTarget == ProEditableMaskTarget.MASK &&
            maskView != ProEditableMaskView.COMPOSITE
    }?.let { ProRaster.MaskInspection(it.layerId, overlay = maskView == ProEditableMaskView.OVERLAY) }
        ?: shownColorRange?.takeIf { colorRangeOverlay }?.let {
            ProRaster.MaskInspection(requireNotNull(it.frame.owner.layer.layerId), overlay = true)
        }
    fun reportMissingSource(missing: ProRaster.MissingLayer) {
        // A failed layer must not inherit another layer's selection or pending tool.
        clearToolDrafts()
        preview = null
        val linked = latestDocument.layers.getOrNull(missing.position)?.originalIdentity != null
        notice = when {
            linked && missing.cause is ProMaskSource.Changed ->
                "This linked original changed. Relink the matching photo in Layers."
            linked -> "This linked original is unavailable. Relink the matching photo in Layers."
            missing.cause is ProMaskSource.Changed ->
                "This photo source changed. The editable mask has been kept."
            else -> "Source for image layer " + (missing.position + 1) + " is unavailable."
        }
    }
    val defringeComparisonLayerId = visibleSubjectDefringe?.owner?.layer?.layerId
    // An already-applied matte can reproduce an equal document with a new preview owner.
    LaunchedEffect(renderDocument, artboardSize, resolver, resetGeneration, showingFinishedOutput,
        ordinaryLayerEdit, maskInspection, visibleSubjectFrame, subjectRenderLayer, defringeComparisonLayerId,
        sharpenComparison, maskCompositeStamp) {
        val renderOwner = currentCoroutineContext()
        val draft = ordinaryLayerEdit
        displayedMaskComposite = null
        if (pristine && !showingFinishedOutput && draft == null && maskInspection == null) {
            preview = null
            layerEditFrame = null
            displayedMaskComposite = maskCompositeStamp
            rendering = false
            if (document.layers.isEmpty()) chrome = true
            return@LaunchedEffect
        }
        rendering = true
        try {
            val (w, h) = artboardSize
            val bitmap = withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                val rendered = if (showingFinishedOutput) {
                    ProRaster.renderOutput(context, document, ProPixelSize(w, h), preview = true) { job.ensureActive() }
                } else {
                    ProRaster.renderBoundSources(context, renderDocument, w, h,
                        preview = true, inspection = maskInspection,
                        defringeComparisonLayerId = defringeComparisonLayerId,
                        sharpenComparison = sharpenComparison) { job.ensureActive() }
                }
                try { job.ensureActive(); rendered }
                catch (cancelled: CancellationException) {
                    if (!rendered.isRecycled) rendered.recycle()
                    throw cancelled
                }
            }
            if (draft == null) {
                preview = bitmap
                layerEditFrame = null
                if (!showingFinishedOutput && maskInspection == null) displayedMaskComposite = maskCompositeStamp
                subjectDisplayed = subjectRenderLayer
            } else if ((layerEditDraft === draft || latestToneLayerEdit === draft) && ownsLayerEdit(draft.owner)) {
                layerEditFrame = ProLayerEditFrame(draft, bitmap)
            } else bitmap.recycle()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (missing: ProRaster.MissingLayer) {
            // A canceled source read can finish with an I/O failure after a new
            // document owns the preview. It must not publish old failure state.
            renderOwner.ensureActive()
            if (visibleSubjectFrame == null) reportMissingSource(missing)
            else {
                preview = null
                subjectDisplayed = null
                subjectMessage = "A photo needed for this cutout preview is unavailable."
            }
        } catch (_: OutOfMemoryError) {
            renderOwner.ensureActive()
            notice = "Preview has too many pixels for available memory."
        } catch (failure: Exception) {
            renderOwner.ensureActive()
            notice = "Preview failed: " + (failure.message ?: "unknown problem")
        } finally { if (renderOwner.isActive) rendering = false }
    }
    val maskPreviewLayer = selected.takeIf {
        section == ProSection.MASK && maskTarget == ProEditableMaskTarget.MASK && active?.paintedMask?.enabled == true
    }
    LaunchedEffect(maskPreviewLayer, document, artboardSize, maskInspection) {
        val index = maskPreviewLayer ?: return@LaunchedEffect
        val (width, height) = artboardSize
        val renderer = ProRaster.MaskStrokePreview(context, document, index, width, height)
        try {
            snapshotFlow {
                layerEditDraft?.takeIf { maskStroke?.owner === it.owner }
            }.conflate().collect { draft ->
                if (draft == null || !ownsLayerEdit(draft.owner)) return@collect
                try {
                    val bitmap = withContext(Dispatchers.Default) {
                        val job = currentCoroutineContext()
                        val image = renderer.render(draft.layer, maskInspection) { job.ensureActive() }
                        try { job.ensureActive(); image }
                        catch (cancelled: CancellationException) { image.recycle(); throw cancelled }
                    }
                    if (maskStroke?.owner === draft.owner && ownsLayerEdit(draft.owner)) {
                        layerEditFrame = ProLayerEditFrame(draft, bitmap)
                        delay(16L)
                    } else bitmap.recycle()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (missing: ProRaster.MissingLayer) {
                    if (ownsLayerEdit(draft.owner)) reportMissingSource(missing)
                } catch (_: OutOfMemoryError) {
                    if (ownsLayerEdit(draft.owner)) {
                        finishMaskStroke(cancel = true)
                        notice = "There is not enough memory to preview this stroke."
                    }
                } catch (failure: Exception) {
                    if (ownsLayerEdit(draft.owner)) {
                        finishMaskStroke(cancel = true)
                        notice = failure.message ?: "The mask preview could not be updated."
                    }
                }
            }
        } finally { renderer.close() }
    }
    fun createBrushDraft(point: BrushPoint, input: ProBrushInput): ProBrushDraft? {
        val layer = active ?: return null
        if (layer.kind != ProLayerKind.DRAWING || !layer.visible || layer.opacity <= 0f ||
            !canEditLayer(selected)) return null
        if (layer.edits.creative.strokes.size >= CreativeRaster.MAX_INK) {
            notice = "This brush layer is full. Add another brush layer or undo a stroke."
            return null
        }
        val dynamics = if (brushDynamicsEnabled) {
            val samples = latestDocument.layers.sumOf { item ->
                item.brushDynamics.sumOf { it.dynamics.pressures.size }
            }
            if (samples > ProBrushDynamics.MAX_DOCUMENT_SAMPLES - ProStrokeSampling.MAX_POINTS) {
                notice = "This project reached the brush dynamics limit. Undo a stroke or use the standard brush."
                return null
            }
            ProBrushDynamics(brushSettings,
                listOf(ProBrushDynamics.pressureByte(brushSettings, input.pressure)),
                if (input.tilt == ProStylusTilt.NEUTRAL) emptyList() else listOf(input.tilt))
        } else null
        val capturedPoint = if (dynamics == null) point else ProStrokeSampling.paintPoint(point)
        nextBrushId += 1
        return ProBrushDraft(nextBrushId, selected,
            InkStroke(listOf(capturedPoint), color = brushColor, thickness = brushSize,
                opacity = brushOpacity, erase = eraserMode), dynamics)
    }

    val brushLayer = selected.takeIf {
        !showingFinishedOutput && section == ProSection.PAINT && active?.kind == ProLayerKind.DRAWING &&
            active.visible && active.opacity > 0f
    }
    val brushSizePixels = remember(document.canvasAspectRatio, maxPreviewPixels) {
        ProMath.dimensions(document, 640, minOf(maxPreviewPixels, 409_600L))
    }
    LaunchedEffect(document, brushLayer, brushSizePixels, resolver, resetGeneration) {
        if (brushLayer == null) return@LaunchedEffect
        val (width, height) = brushSizePixels
        val renderer = ProRaster.BrushPreview(resolver, document, brushLayer, width, height, context)
        fun ownsDraft(draft: ProBrushDraft): Boolean =
            activeStroke?.id == draft.id && draft.layer == brushLayer && selected == brushLayer &&
                section == ProSection.PAINT && latestDocument == document
        try {
            // Let the current frame finish when the pointer moves again. A long drag
            // still shows frames continuously and the next render uses the newest sample.
            snapshotFlow { activeStroke }.conflate().collect { draft ->
                if (draft == null || (draft.dynamics == null && draft.stroke.points.size < 2) ||
                    !ownsDraft(draft)) return@collect
                try {
                    val bitmap = withContext(Dispatchers.Default) {
                        val job = currentCoroutineContext()
                        val image = renderer.render(draft.stroke, draft.dynamics) { job.ensureActive() }
                        try {
                            job.ensureActive()
                            image
                        } catch (cancelled: CancellationException) {
                            image.recycle()
                            throw cancelled
                        }
                    }
                    if (ownsDraft(draft)) {
                        brushFrame = ProBrushFrame(draft.id, bitmap)
                        // Avoid allocating a full preview for every high-rate touch sample.
                        delay(16L)
                    } else bitmap.recycle()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (missing: ProRaster.MissingLayer) {
                    if (ownsDraft(draft)) reportMissingSource(missing)
                } catch (_: OutOfMemoryError) {
                    if (ownsDraft(draft)) {
                        clearToolDrafts()
                        notice = "Preview has too many pixels for available memory."
                    }
                } catch (failure: Exception) {
                    if (ownsDraft(draft)) {
                        clearToolDrafts()
                        notice = "Preview failed: " + (failure.message ?: "unknown problem")
                    }
                }
            }
        } finally { renderer.close() }
    }
    LaunchedEffect(notice) {
        if (notice.isNotBlank()) {
            delay(5000L); notice = ""
        }
    }

    fun groupMaskInForeground(): Boolean =
        section == ProSection.MASK && ownsDocumentDeck() && !finishedOutput &&
            !showFile && !showHelp && !showProjects && !showSave && !showExport && !showExportRecovery &&
            !confirmDelete && pendingSavedDelete == null && pendingReplace == null &&
            linkedOriginalsRequest == null && addPickerOwner == null

    fun groupMaskControls(group: ProLayerNode.Group, ownsControls: () -> Boolean): ProGroupMaskWorkspaceControls {
        val unlocked = document.layerTree?.canEdit(group.id) == true
        return ProGroupMaskWorkspaceControls(
            updateMask = { transform -> if (ownsControls()) updateGroupMask(group, transform) },
            requestPhotoCopy = { photo -> copyPhotoRangeToGroup(group, photo, ownsControls) },
            report = { notice = it },
            densityDraft = visibleGroupDensity?.second,
            changeDensity = { density ->
                if (ownsControls() && unlocked && groupMaskStroke == null) {
                    groupEdit(group.id)?.let { groupDensityEdit = it to density }
                }
            },
            finishDensity = {
                val draft = groupDensityEdit
                if (ownsControls() && draft != null && draft.first.id == group.id &&
                    draft.first.original === document && ownsGroupEdit(draft.first)) {
                    groupDensityEdit = null
                    if (applyGroupEdit(draft.first) { tree ->
                        tree.groupMask(group.id, group.mask?.copy(density = draft.second))
                    } && draft.second == 0) groupMaskPainting = false
                }
            },
            painting = groupMaskPainting,
            brush = groupMaskBrush,
            togglePainting = {
                if (ownsControls() && unlocked && group.mask?.enabled == true && group.mask.density > 0) {
                    cancelGesture()
                    groupMaskPainting = !groupMaskPainting
                }
            },
            changeBrush = { brush ->
                if (ownsControls() && unlocked && groupMaskPainting) {
                    groupMaskStroke = null
                    groupMaskBrush = brush
                }
            },
            view = groupMaskView,
            canInspect = groupMaskStroke == null,
            changeView = { view ->
                if (ownsControls() && groupMaskStroke == null && group.mask?.enabled == true) {
                    groupMaskView = view
                }
            }
        )
    }

    fun advancedLayerControls(owner: ProLayerEditOwner, draft: ProLayerEditDraft?): ProAdvancedLayerControls {
        fun ownsTransform(): Boolean =
            ownsDocumentDeck() && advancedTransformOwner === owner && ownsLayerEdit(owner) &&
                !showFile && !showHelp && !showProjects && !showSave && !showExport &&
                !showExportRecovery && !confirmDelete

        fun stagePose(requested: ProPrecisionTransform): Boolean {
            if (!ownsTransform() || !ProLayerPrecision.accepts(owner.layer, requested) ||
                requested.hasPerspective && !ProLayerPrecision.supportsPerspective(owner.document, owner.layer)) return false
            layerEditDraft = ProLayerEditDraft(owner, owner.layer.copy(
                advancedPrecision = ProLayerPrecision.canonical(requested, allowPerspective = requested.hasPerspective)
            ))
            return true
        }

        return ProAdvancedLayerControls(
            document = owner.document, layer = owner.layer, draftLayer = draft?.layer ?: owner.layer,
            owner = owner, draft = draft, frameReady = layerEditFrame?.draft === draft,
            updatePose = { update ->
                if (ownsTransform()) {
                    val liveLayer = layerEditDraft?.takeIf { it.owner === owner }?.layer ?: owner.layer
                    val livePose = liveLayer.advancedPrecision ?: ProLayerPrecision.neutral
                    if (!stagePose(update(livePose))) notice = if (owner.layer.kind == ProLayerKind.IMAGE) {
                        "This photo perspective exceeds the transform limit."
                    } else "This perspective would put part of the path beyond the transform limit."
                }
            },
            setExactPose = { requested -> layerEditDraft === draft && stagePose(requested) },
            apply = {
                if (ownsTransform()) {
                    val edit = draft?.takeIf { it.owner === owner && layerEditDraft === it }
                    val frame = layerEditFrame?.takeIf { it.draft === edit }
                    val requiresFrame = owner.layer.advancedPrecision?.hasPerspective == true ||
                        edit?.layer?.advancedPrecision?.hasPerspective == true
                    if (edit != null && edit.layer != owner.layer && (!requiresFrame || frame != null) &&
                        commit(withEditedLayer(owner, edit.layer))) {
                        if (requiresFrame && frame != null) preview = frame.bitmap
                        closeAdvancedTransform()
                        notice = "Advanced transform applied."
                    }
                }
            },
            cancel = { if (ownsDocumentDeck() && advancedTransformOwner === owner) closeAdvancedTransform() }
        )
    }

    val available = canEditDocument() && liquifyState.retextureApplying == null && insetBevelApply == null && !localTone.working
    val hasPrecisionPhoto = document.layers.any { it.precisionPng16 != null }
    val exportAvailable = available && exportJournalReady &&
        (pendingExport != null || ProMath.valid(document) && !hasPrecisionPhoto)
    val exportUnavailable = when {
        pendingExport != null -> null
        hasPrecisionPhoto -> "Bring this work to Regular to export a 16-bit PNG."
        !ProMath.valid(document) -> "Add a layer before exporting."
        else -> null
    }
    val hasUnsavedWork = linkedDraftDirty || workspaceSnapshot().isDirty(document)
    val hasWork = documentEstablished || resetDocument != null || document != ProDocument() ||
        history.undo.isNotEmpty() || history.redo.isNotEmpty()
    val operationUnavailable = "Finish the current operation first."
    // The original BoxWithConstraints used a SubcomposeLayout for the entire
    // Pro workspace. Its disposable nested slot table could fail during Android
    // activity teardown after rapid layer/brush changes. The workspace needs
    // no subcomposition: a normal Box and configuration-aware panel bound
    // preserve usable canvas space without a nested composition lifecycle.
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val panelHeight = screenHeight * if (screenHeight < 420.dp) .25f else .36f
    val progress = when {
        exporting -> "Exporting locally…"
        savingProject -> "Saving project…"
        busy -> "Opening images…"
        rendering && (!pristine || showingFinishedOutput) && preview == null -> "Preparing preview…"
        else -> null
    }
    ProWorkspaceFrame(
        chrome = chrome,
        progress = progress,
        header = {
            if (chrome) {
                EditorWorkspaceHeader(
                    workspace = WorkspaceMode.PRO,
                    commands = listOf(
                        WorkspaceCommand(WorkspaceCommandId.OPEN_MEDIA, "New Photo", available,
                            if (!available) operationUnavailable else null) {
                            requestDeparture(ProDestination.OpenPhoto)
                        },
                        WorkspaceCommand(WorkspaceCommandId.NEW, "New Canvas", available,
                            if (!available) operationUnavailable else null) {
                            requestDeparture(ProDestination.NewCanvas)
                        },
                        WorkspaceCommand(WorkspaceCommandId.OPEN_PROJECT, "Open project…", available,
                            if (!available) operationUnavailable else null, onInvoke = ::openProjects),
                        WorkspaceCommand(WorkspaceCommandId.OPEN_OPENRASTER, "Import OpenRaster…", available,
                            if (!available) operationUnavailable else null) {
                            requestDeparture(ProDestination.ImportLayered(ProLayeredFormat.OPEN_RASTER))
                        },
                        WorkspaceCommand(WorkspaceCommandId.OPEN_PSD, "Import PSD…", available,
                            if (!available) operationUnavailable else null) {
                            requestDeparture(ProDestination.ImportLayered(ProLayeredFormat.PSD))
                        },
                        WorkspaceCommand(WorkspaceCommandId.OPEN_EMBEDDED_PRO, "Open Pro package…", available,
                            if (!available) operationUnavailable else null) {
                            requestDeparture(ProDestination.ImportLayered(ProLayeredFormat.EMBEDDED_PRO))
                        },
                        WorkspaceCommand(WorkspaceCommandId.OPEN_LINKED_PRO, "Open linked Pro file…", available,
                            if (!available) operationUnavailable else null) {
                            requestDeparture(ProDestination.ImportLayered(ProLayeredFormat.LINKED_PRO))
                        },
                        WorkspaceCommand(WorkspaceCommandId.SAVE, "Save project",
                            available && ProMath.valid(document) &&
                                (saveTarget.savedRef == null || hasUnsavedWork),
                            when {
                                !ProMath.valid(document) -> "Add a layer before saving this setup."
                                saveTarget.savedRef != null && !hasUnsavedWork -> "Already saved."
                                !available -> "Finish the current operation first."
                                else -> null
                            }) { startSave() },
                        WorkspaceCommand(WorkspaceCommandId.SAVE_AS, "Save project as…",
                            available && ProMath.valid(document),
                            if (!ProMath.valid(document)) "Add a layer before saving this setup." else null) {
                            startSave(asCopy = true)
                        },
                        WorkspaceCommand(WorkspaceCommandId.EXPORT, "Export image…",
                            exportAvailable, exportUnavailable) {
                            if (!cancelGesture() && !hasUnresolvedToolDraft()) {
                                showExportRecovery = pendingExport != null
                                showExport = !showExportRecovery
                            }
                        },
                        WorkspaceCommand(WorkspaceCommandId.EXPORT_OPENRASTER, "Export OpenRaster…",
                            exportAvailable, if (pendingExport == null && hasPrecisionPhoto)
                                "OpenRaster export does not support 16-bit photo layers. Save a Pro project to keep this work editable."
                            else exportUnavailable,
                            onInvoke = { prepareLayeredExport(ProLayeredFormat.OPEN_RASTER) }),
                        WorkspaceCommand(WorkspaceCommandId.EXPORT_PSD, "Export PSD…",
                            exportAvailable, if (pendingExport == null && hasPrecisionPhoto)
                                "PSD export does not support 16-bit photo layers. Save a Pro project to keep this work editable."
                            else exportUnavailable,
                            onInvoke = { prepareLayeredExport(ProLayeredFormat.PSD) }),
                        WorkspaceCommand(WorkspaceCommandId.EXPORT_EMBEDDED_PRO, "Export Pro package…",
                            available && exportJournalReady && (ProMath.valid(document) || pendingExport != null),
                            if (!ProMath.valid(document) && pendingExport == null) "Add a layer before exporting." else null,
                            onInvoke = { prepareLayeredExport(ProLayeredFormat.EMBEDDED_PRO) }),
                        WorkspaceCommand(WorkspaceCommandId.EXPORT_LINKED_PRO, "Export linked Pro file…",
                            available && exportJournalReady && (ProMath.valid(document) || pendingExport != null),
                            if (!ProMath.valid(document) && pendingExport == null) "Add a layer before exporting." else null,
                            onInvoke = { prepareLayeredExport(ProLayeredFormat.LINKED_PRO) }),
                        WorkspaceCommand(WorkspaceCommandId.RESET, "Reset all edits", available && hasWork,
                            if (!hasWork) "There is no Pro work to reset." else if (!available) operationUnavailable else null,
                            onInvoke = ::resetAllEdits),
                        WorkspaceCommand(WorkspaceCommandId.DELETE, "Delete", available && hasWork,
                            if (!hasWork) "There is no Pro work to delete." else if (!available) operationUnavailable else null) {
                            deleteError = null
                            confirmDelete = true
                        },
                        WorkspaceCommand(WorkspaceCommandId.HELP, "Help", available) { showHelp = true }
                    ),
                    canUndo = available && history.undo.isNotEmpty(),
                    canRedo = available && history.redo.isNotEmpty(),
                    onUndo = { restoreHistory(undo = true) },
                    onRedo = { restoreHistory(undo = false) },
                    onChooseWorkspace = ::requestSwitch,
                    menuExpanded = showFile, onMenuExpandedChange = { showFile = it },
                    enabled = available, onBack = ::requestBack
                )
                val status = notice.ifBlank { if (linkedDraftDirty) "Unsaved linked work" else "" }
                if (status.isNotBlank()) Text(status, color = EditorMint, fontSize = 12.sp,
                    maxLines = 2, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
            }
        },
        canvas = {
            if (document.layers.isEmpty() && !hasWork) {
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 44.dp)
                        .verticalScroll(rememberScrollState())) {
                    Text("Open a photo or create a canvas from Options.",
                        color = EditorWhite, fontSize = 16.sp)
                }
                Text("© 2026 Greenezone Software LLC", color = EditorMuted, fontSize = 11.sp,
                    modifier = Modifier.align(Alignment.BottomStart).padding(12.dp))
            } else {
                val draftFrame = layerEditFrame?.takeIf {
                    it.draft === visibleLayerEdit ||
                        (it.draft.owner === maskStroke?.owner && it.draft.owner === visibleLayerEdit?.owner)
                }
                val bitmap = draftFrame?.bitmap ?: if (pristine && !showingFinishedOutput &&
                    maskInspection == null) null else preview
                val live = brushFrame?.takeIf {
                    it.draftId == activeStroke?.id && selected == brushLayer &&
                        dragStart?.document == document
                }?.bitmap
                val (canvasW, canvasH) = artboardSize
                val canEditTarget = if (activeGroup == null) canEditLayer(selected)
                    else (section == ProSection.MASK || section == ProSection.PIXEL && shownGroupFilter != null) &&
                        document.layerTree?.canEdit(activeGroup.id) == true
                val canEdit = available && grouping == null && !showingFinishedOutput &&
                    composedCubicBoolean == null &&
                    (section == ProSection.LAYERS || canEditTarget || ProMath.sizedBlankCanvas(document)) &&
                    (pristine || bitmap != null || document.layers.none { it.kind == ProLayerKind.IMAGE && it.visible })
                val displaySize = if (showingFinishedOutput && bitmap != null) {
                    bitmap.width to bitmap.height
                } else artboardSize
                val showMoveGuides = chrome && moveGuideSnap && section == ProSection.MOVE &&
                    !showingFinishedOutput && advancedTransformOwner == null &&
                    active?.visible == true && active.opacity > 0f
                ProCanvasSurface(live ?: bitmap, displaySize, document.background.argb,
                    section, active.takeUnless { showingFinishedOutput }, viewport, chrome, canEdit,
                    draftSelection.takeUnless { showingFinishedOutput },
                    (if (authoredRepairKind != null) currentCloneDonor(active)?.position?.marker else retouchSource)
                        .takeUnless { showingFinishedOutput || shownCloneDonorReview != null },
                    actions = ProCanvasActions(
                        toggleControls = {
                            if (polygonSelection == null && liquifyState.liquifyAreaCapture == null && maskCorrectionReview == null &&
                                cloneDonorReview == null && fillReview == null && liquifyState.liquifyStrengthEdit == null) {
                                chrome = !chrome
                            }
                        },
                        hold = { point ->
                            if (section == ProSection.LAYERS) {
                                ProHitMath.pick(document, point.x, point.y, canvasW, canvasH)
                                    ?.let(::selectLayer)
                            } else if (section == ProSection.PAINT && active?.kind == ProLayerKind.DRAWING &&
                                active.visible && active.opacity > 0f && !eraserMode) {
                                if (pristine || bitmap != null) {
                                    brushColor = (bitmap?.let {
                                        val x = (point.x * it.width).toInt().coerceIn(0, it.width - 1)
                                        val y = (point.y * it.height).toInt().coerceIn(0, it.height - 1)
                                        it.getPixel(x, y)
                                    } ?: document.background.argb) or -0x1000000
                                    notice = "Brush color sampled from canvas."
                                }
                            } else if (section == ProSection.RETOUCH && authoredRepairKind == null && !localTone.isOpen &&
                                active?.kind == ProLayerKind.IMAGE &&
                                active.visible && active.opacity > 0f) {
                                val target = ProMath.canvasToImageNormalized(active, canvasW, canvasH, point)
                                val source = retouchSourceImage
                                if (active.liquify != null) {
                                    notice = "Clear this photo’s Liquify strokes before using the clone stamp or soft repair."
                                } else if (target == null) notice = "Press inside the selected image."
                                else if (source == null) {
                                    retouchSource = point
                                    retouchSourceImage = target
                                    notice = "Source set. Press and hold a destination to stamp."
                                } else if (active.retouches.size < ProToolMath.MAX_RETOUCH) {
                                    val mark = ProRetouchMark(retouchKind, source.x, source.y,
                                        target.x, target.y, retouchRadius, retouchStrength)
                                    changeLayer { it.copy(retouches = it.retouches + mark) }
                                } else notice = "This image already has 80 retouch marks."
                            }
                        },
                        dragStart = start@{ point, input ->
                            if (section == ProSection.PIXEL && shownGroupFilter != null) {
                                startGroupFilterStroke(point, input)
                                return@start
                            }
                            if (section == ProSection.PIXEL && effectMaskEditor != null) {
                                beginEffectMaskStroke(active, point, canvasW, canvasH, input)
                                return@start
                            }
                            if (section == ProSection.RETOUCH && localTone.isOpen) {
                                beginLocalTone(active, point, canvasW, canvasH)
                                return@start
                            }
                            if (section == ProSection.RETOUCH && authoredRepairKind != null) {
                                beginClone(active, point, canvasW, canvasH)
                                return@start
                            }
                            if (composedCubicEditing != null) {
                                beginCubicPoint(composedCubicEditing, point, canvasW, canvasH)
                                return@start
                            }
                            if (section == ProSection.SUBJECT) {
                                if (liquifyState.retextureEdit != null) beginRetexture(point, canvasW, canvasH)
                                else if (liquifyState.showLiquify) beginLiquify(active, point, canvasW, canvasH)
                                else startSubjectStroke(point, canvasW, canvasH)
                                return@start
                            }
                            if (section == ProSection.MASK) {
                                if (activeGroup != null) startGroupMaskStroke(activeGroup, point, input)
                                else beginMaskStroke(active, point, canvasW, canvasH, input)
                                return@start
                            }
                            if (grouping != null || !canEditLayer(selected) ||
                                section == ProSection.SELECT &&
                                    (showRefinement || showSavedColorRanges || colorRangeOwner != null || polygonSelection != null)
                            ) return@start
                            if (section == ProSection.SELECT && drawsOnCombinedCoverage &&
                                (compoundSelection !== composedSelection || showSavedSelections || !ownsDocumentDeck())
                            ) return@start
                            if (section == ProSection.SELECT && !drawsOnCombinedCoverage &&
                                compoundSelection?.hasRefinedInversion == true) {
                                notice = "Undo the inversion after refinement before adding shapes."
                                return@start
                            }
                            dragStart = historyEntry(latestDocument)
                            if (section == ProSection.PAINT && active?.kind == ProLayerKind.DRAWING &&
                                active.visible && active.opacity > 0f) {
                                activeStroke = createBrushDraft(point, input)
                            }
                            if (section == ProSection.SELECT && active?.visible == true && active.opacity > 0f &&
                                (if (compoundSelection == null) {
                                    active.kind == ProLayerKind.IMAGE || active.kind == ProLayerKind.ADJUSTMENT
                                } else active.kind == ProLayerKind.IMAGE || active.kind == ProLayerKind.SHAPE)) {
                                selectionBeforeDrag = draftSelection
                                selectionStart = point
                                draftSelection = if (selectionKind == ProSelectionKind.LASSO)
                                    ProSelection(selectionKind, points = listOf(point))
                                else ProToolMath.rectangle(point, point, selectionKind)
                            }
                        },
                        drag = drag@{ start, point, input ->
                            if (section == ProSection.PIXEL && shownGroupFilter != null) {
                                extendGroupFilterStroke(point, input)
                                return@drag
                            }
                            if (section == ProSection.PIXEL && effectMaskEditor != null) {
                                extendEffectMaskStroke(point, input)
                                return@drag
                            }
                            if (section == ProSection.RETOUCH && localTone.isOpen) {
                                localTone.extend(point, ::ownsLocalTone)
                                return@drag
                            }
                            if (section == ProSection.RETOUCH && authoredRepairKind != null) {
                                extendClone(point)
                                return@drag
                            }
                            if (composedCubicEditing != null) {
                                updateCubicPoint(point)
                                return@drag
                            }
                            if (section == ProSection.SUBJECT) {
                                if (liquifyState.retextureEdit != null) extendRetexture(point)
                                else if (liquifyState.showLiquify) extendLiquify(point) else extendSubjectStroke(point)
                                return@drag
                            }
                            if (section == ProSection.MASK) {
                                if (activeGroup != null) extendGroupMaskStroke(point, input) else extendMaskStroke(point, input)
                                return@drag
                            }
                            val before = dragStart?.document
                            val item = before?.layers?.getOrNull(selected)
                            if (before != null && before === latestDocument && item != null) when (section) {
                                ProSection.PAINT -> activeStroke?.let { draft ->
                                    val stroke = draft.stroke
                                    if (draft.layer == selected) {
                                        val dynamics = draft.dynamics
                                        if (dynamics != null) {
                                            val capturedPoint = ProStrokeSampling.paintPoint(point)
                                            val (nextStroke, nextDynamics) = ProStrokeSampling.appendStyled(
                                                stroke, dynamics, capturedPoint, input.pressure, before.canvasAspectRatio, input.tilt)
                                            activeStroke = draft.copy(stroke = nextStroke, dynamics = nextDynamics)
                                        } else if (stroke.points.last() != point) {
                                            val points = ProStrokeSampling.append(stroke.points, point, before.canvasAspectRatio)
                                            activeStroke = draft.copy(stroke = stroke.copy(points = points))
                                        }
                                    }
                                }
                                ProSection.SELECT -> if (selectionStart != null) {
                                    draftSelection = if (selectionKind == ProSelectionKind.LASSO) {
                                        val points = draftSelection?.points.orEmpty()
                                        ProSelection(selectionKind, points = ProStrokeSampling.append(
                                            points, point, before.canvasAspectRatio, ProToolMath.MAX_LASSO_POINTS))
                                    } else ProToolMath.rectangle(start, point, selectionKind)
                                }
                                else -> Unit
                            }
                        },
                        dragEnd = end@{ cancel ->
                            if (section == ProSection.PIXEL && shownGroupFilter != null) {
                                finishGroupFilterStroke(cancel)
                                return@end
                            }
                            if (section == ProSection.PIXEL && effectMaskEditor != null) {
                                finishEffectMaskStroke(cancel)
                                return@end
                            }
                            if (section == ProSection.RETOUCH && localTone.isOpen) {
                                localTone.finish(cancel, ::ownsLocalTone)
                                return@end
                            }
                            if (section == ProSection.RETOUCH && authoredRepairKind != null) {
                                finishClone(cancel)
                                return@end
                            }
                            if (cubicGesture != null) {
                                finishCubicPoint(cancel)
                                return@end
                            }
                            if (section == ProSection.SUBJECT) {
                                if (liquifyState.retextureEdit != null) finishRetexture(cancel)
                                else if (liquifyState.showLiquify) finishLiquify(cancel) else finishSubjectStroke(cancel)
                                return@end
                            }
                            if (section == ProSection.MASK) {
                                if (activeGroup != null) finishGroupMaskStroke(cancel) else finishMaskStroke(cancel)
                                return@end
                            }
                            val before = dragStart
                            if (cancel || before?.document !== latestDocument) {
                                if (selectionStart != null) {
                                    draftSelection = if (before?.document === latestDocument) selectionBeforeDrag else null
                                }
                            } else if (section == ProSection.SELECT && selectionStart != null) {
                                if (selected == before?.selectedLayer) {
                                    compoundSelection?.let { appendCompoundShape(it, draftSelection) }
                                }
                            } else if (section == ProSection.PAINT) {
                                activeStroke?.let { draft ->
                                    if (draft.layer == selected && draft.stroke.points.size > 1) {
                                        // Keep the last real draft pixels visible until the
                                        // committed preview at full resolution is ready.
                                        brushFrame?.takeIf { it.draftId == draft.id }
                                            ?.let { preview = it.bitmap }
                                        changeLayer { it.withBrushStroke(draft.stroke, draft.dynamics) }
                                    }
                                }
                            }
                            dragStart = null
                            activeStroke = null
                            brushFrame = null
                            selectionStart = null
                            selectionBeforeDrag = null
                        },
                        changeView = { viewport = it },
                        beginObject = if (composedCubicEditing == null && advancedTransformOwner == null)
                            ::beginObjectEdit else null,
                        tapTool = { point, input ->
                            if (section == ProSection.PAINT && brushDynamicsEnabled &&
                                active?.kind == ProLayerKind.DRAWING) {
                                createBrushDraft(point, input)?.let { draft ->
                                    changeLayer { it.withBrushStroke(draft.stroke, draft.dynamics) }
                                }
                                true
                            } else if (section == ProSection.PIXEL && shownGroupFilter != null) {
                                if (startGroupFilterStroke(point, input)) finishGroupFilterStroke(cancel = false)
                                true
                            } else if (section == ProSection.PIXEL && effectMaskEditor != null) {
                                if (beginEffectMaskStroke(active, point, canvasW, canvasH, input)) {
                                    finishEffectMaskStroke(cancel = false)
                                }
                                true
                            } else if (section == ProSection.SELECT && polygonGestureOwner != null) {
                                addPolygonVertex(polygonGestureOwner, point)
                                true
                            } else if (section == ProSection.SELECT && colorRangeOwner != null) {
                                takeColorRangeSample(point, canvasW, canvasH)
                            } else if (section == ProSection.RETOUCH && localTone.isOpen) {
                                if (beginLocalTone(active, point, canvasW, canvasH)) localTone.finish(false, ::ownsLocalTone)
                                true
                            } else if (section == ProSection.RETOUCH && shownCloneDonorReview != null) {
                                pickReplacementDonor(shownCloneDonorReview, point, canvasW, canvasH)
                                true
                            } else if (section == ProSection.RETOUCH && authoredRepairKind?.needsDonor == false) {
                                beginClone(active, point, canvasW, canvasH)
                                finishClone(cancel = false)
                                true
                            } else if (section == ProSection.RETOUCH && authoredRepairKind != null) {
                                setCloneDonor(active, point, canvasW, canvasH)
                            } else if (composedCubicEditing != null) {
                                if (beginCubicPoint(composedCubicEditing, point, canvasW, canvasH)) {
                                    finishCubicPoint(cancel = false)
                                }
                                true
                            } else if (section == ProSection.SUBJECT) {
                                if (liquifyState.retextureEdit != null) {
                                    if (beginRetexture(point, canvasW, canvasH)) finishRetexture(cancel = false)
                                    true
                                } else if (liquifyState.showLiquify) {
                                    val area = composingLiquifyAreaCapture
                                    if (area != null) addLiquifyAreaCorner(area, point, canvasW, canvasH)
                                    else if (liquifyState.liquifyBrush.mode.usesSinglePoint && beginLiquify(active, point, canvasW, canvasH)) {
                                        finishLiquify(cancel = false)
                                    }
                                    true
                                } else startSubjectStroke(point, canvasW, canvasH).also {
                                    if (it) finishSubjectStroke(cancel = false)
                                }
                            } else if (activeGroup != null) {
                                startGroupMaskStroke(activeGroup, point, input).also {
                                    if (it) finishGroupMaskStroke(cancel = false)
                                }
                            } else beginMaskStroke(active, point, canvasW, canvasH, input).also {
                                if (it) finishMaskStroke(cancel = false)
                            }
                        }
                    ), modifier = Modifier.fillMaxSize(),
                    draftLayer = visibleLayerEdit?.takeIf { it.sliderControl == null }?.layer,
                    toolGestureOwner = if (section == ProSection.RETOUCH && localTone.isOpen) {
                        localTone.binding ?: localTone.opening
                    } else if (section == ProSection.RETOUCH && authoredRepairKind != null) {
                        shownFillReview ?: shownCloneDonorReview ?:
                            Pair(Triple(saveTarget.workId, sourceRevision, active?.layerId),
                            Triple(authoredRepairKind, cloneDonorMode, cloneDonor))
                    } else if (section == ProSection.SUBJECT && liquifyState.showLiquify) {
                        renderedRetexture?.owner ?: composingLiquifyAreaCapture?.owner ?: liquifyState.liquifyBinding ?: liquifyState.liquifyOpening
                    } else if (showMoveGuides) {
                        Triple(ownerId, saveTarget.workId, Triple(contentRevision, selected, active))
                    } else shownGroupFilter ?: effectMaskEditor ?: cubicGestureOwner ?: maskGestureOwner ?:
                        selectionGestureOwner ?: visibleSubjectFrame,
                    cubicEditing = composedCubicEditing,
                    captureStylusTilt = brushDynamicsEnabled && brushStylusTilt,
                    filterMaskPressure = section == ProSection.PIXEL &&
                        (shownGroupFilter?.brush?.penPressure == true || effectMaskEditor != null && effectMaskBrush.penPressure),
                    moveGuides = showMoveGuides,
                    guideArtboard = ProGuideArtboard(saveTarget.workId, nativeArtboardSize),
                    rulerSize = nativeArtboardSize.takeIf {
                        chrome && artboardRulers && section == ProSection.MOVE && !showingFinishedOutput
                    },
                    polygonVertices = polygonSelection?.takeIf { !showingFinishedOutput && ownsPolygon(it) }
                        ?.draft?.vertices.orEmpty(),
                    lockControlsVisible = polygonSelection != null || composingLiquifyAreaCapture != null ||
                        composingMaskCorrectionReview != null || shownColorRangeRefinement != null ||
                        shownCloneDonorReview != null || shownLiquifyStrength != null,
                    liquifyArea = if (liquifyState.showLiquify && chrome && expanded && liquifyState.retextureEdit == null && liquifyState.liquifyStrokeReview == null) {
                        ProLiquifyAreaGuide(liquifyState.liquifyArea?.takeIf { it.first === currentLiquifyBinding(active) }?.second,
                            composingLiquifyAreaCapture?.first)
                    } else null,
                    liquifyProtection = liquifyState.liquifyProtectionPreview?.takeIf {
                        it.record == activeProtection && it.owner === visibleLiquifyOwner
                    }?.bitmap,
                    compoundCoverage = groupFilterInspection ?: effectMaskInspection ?: groupMaskInspection ?: linkedMaskInspection
                        ?: coveragePreview?.takeIf { it.first == visibleCompound }?.second,
                    subjectGuides = if (visibleSubjectFrame != null && shownMatte == null) {
                        subjectGuidance?.hints.orEmpty().map {
                            ProVisibleSubjectGuide(it.kind, it.points, it.radius)
                        } + listOfNotNull(subjectStroke?.let {
                            ProVisibleSubjectGuide(it.kind, it.points, SUBJECT_GUIDE_RADIUS)
                        })
                    } else emptyList())
            }
        },
        deck = {
            if (chrome) {
                if (hasWork && expanded) {
                    key(section, showLayerProperties, showAdd, showSavedSelections, showSavedColorRanges, showRefinement) {
                        ProActiveToolDeck(panelHeight, shownGroupFilter ?: effectMaskEditor) {
                            if (section == ProSection.LAYERS) ProToolDeckContent {
                                if (showAdd) {
                                    Text("Add a layer", color = EditorWhite,
                                        modifier = Modifier.padding(horizontal = 12.dp))
                                    ProAddPhotoButtons(available, canAddPrecisionPhoto(document)) { precision ->
                                        if (ownsDocumentDeck()) {
                                            showAdd = false
                                            openImagePicker(precision)
                                        }
                                    }
                                    TextButton(enabled = available, onClick = { if (ownsDocumentDeck()) addCreative(ProLayerKind.SHAPE) }) {
                                        Text("Shape layer", color = EditorWhite)
                                    }
                                    TextButton(enabled = available, onClick = ::addCubicPath,
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-add-cubic-path")) {
                                        Text("Cubic path", color = EditorWhite)
                                    }
                                    TextButton(enabled = available, onClick = { if (ownsDocumentDeck()) addCreative(ProLayerKind.DRAWING) }) {
                                        Text("Paint layer", color = EditorWhite)
                                    }
                                    TextButton(enabled = available, onClick = { if (ownsDocumentDeck()) addCreative(ProLayerKind.ADJUSTMENT) }) {
                                        Text("Adjustment layer", color = EditorWhite)
                                    }
                                    TextButton(enabled = available, onClick = { if (ownsDocumentDeck()) showAdd = false }) { Text("Cancel") }
                                } else if (showLayerProperties && active != null) {
                                    TextButton(enabled = available, onClick = {
                                        cancelGesture()
                                        showLayerProperties = false
                                    }) { Text("Layer list") }
                                    Text(
                                        active.name, color = EditorWhite,
                                        modifier = Modifier.padding(horizontal = 14.dp)
                                            .testTag("pro-layer-properties-target")
                                    )
                                    val layersBelow = document.layers.take(selected).filter { layer ->
                                        layer.visible && layer.opacity > 0f && when (layer.kind) {
                                            ProLayerKind.DRAWING -> layer.edits.creative.strokes.isNotEmpty()
                                            ProLayerKind.ADJUSTMENT ->
                                                layer.effect != ProPixelEffect.NONE || layer.edits.grade != Grade()
                                            else -> true
                                        }
                                    }
                                    val below = layersBelow.lastOrNull()
                                    val emptyBackdrop = document.background == ProBackground.TRANSPARENT &&
                                        layersBelow.none { it.kind != ProLayerKind.ADJUSTMENT }
                                    val backdrop = if (below == null || emptyBackdrop) {
                                        "Backdrop: " + document.background.label + " canvas"
                                    } else {
                                        "Layer below: " + below.name + " · " + document.background.label + " canvas"
                                    }
                                    val guidance = when {
                                        !active.visible -> "Show this layer to preview its blend and opacity."
                                        active.opacity <= 0f -> "Raise this layer's opacity to preview blending."
                                        emptyBackdrop && active.kind == ProLayerKind.ADJUSTMENT ->
                                            "Add visible content below this adjustment or choose an opaque canvas."
                                        emptyBackdrop ->
                                            "Add a visible layer below to see blending where they overlap."
                                        below == null && document.background == ProBackground.WHITE ->
                                            "Screen and Overlay produce white over this white canvas."
                                        else -> "Blending changes the selected layer where it overlaps the backdrop."
                                    }
                                    val target = selected
                                    val tree = latestDocument.layerTree
                                    val leaf = active.layerId?.let { tree?.node(it) as? ProLayerNode.Layer }
                                    val current = available && activeGroupId == null && grouping == null &&
                                        ownsDocumentDeck() && latestDocument.layers.getOrNull(target) === active &&
                                        (tree == null || leaf != null && tree.paintOrder.getOrNull(target) == leaf.id &&
                                            document.indexOfLayerId(leaf.id) == target)
                                    val editable = current && canEditLayer(target)
                                    val disabledReason = when {
                                        !available || editable -> null
                                        current && tree != null && leaf != null && !tree.canChangeLock(leaf.id) ->
                                            "Locked by group"
                                        current && leaf?.locked == true -> "This layer is locked."
                                        else -> "This layer is unavailable for editing."
                                    }
                                    ProBlendPanel(
                                        layer = panelLayer ?: active,
                                        backdrop = backdrop,
                                        guidance = guidance,
                                        enabled = editable,
                                        disabledReason = disabledReason,
                                        onMode = { mode ->
                                            if (section == ProSection.LAYERS && showLayerProperties &&
                                                sliderControl === latestSliderControl && selected == target &&
                                                latestDocument.layers.getOrNull(target) === active &&
                                                active.blend != mode) changeLayer { it.copy(blend = mode) }
                                        },
                                        onOpacity = { opacity ->
                                            if (selected == target && latestDocument.layers.getOrNull(target) === active) {
                                                changeLayer({ it.copy(opacity = opacity) }, true)
                                            }
                                        },
                                        onOpacityDone = ::finishSlider
                                    )
                                } else {
                                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        TextButton(onClick = ::openLayerCreation,
                                            enabled = available && document.layers.size < ProMath.MAX_LAYERS) {
                                            Text("+ Add layer", color = EditorMint)
                                        }
                                        if (active != null && grouping == null) {
                                            TextButton(enabled = available && canEditLayer(selected), onClick = ::openLayerProperties) {
                                                Text("Layer properties")
                                            }
                                            TextButton(onClick = { viewport = ProViewport() }, enabled = available) {
                                                Text("Fit canvas")
                                            }
                                            if (document.linkedFinishes.isNotEmpty()) {
                                                TextButton(enabled = available, onClick = {
                                                    if (!cancelGesture() && !hasUnresolvedToolDraft()) {
                                                        finishedOutput = !showingFinishedOutput
                                                        viewport = ProViewport()
                                                    }
                                                }) {
                                                    Text(if (showingFinishedOutput) "Edit native layers" else "Preview finished output")
                                                }
                                            }
                                        }
                                    }
                                    val selection = grouping?.takeIf { it.original === document }
                                    if (active != null && selection == null) {
                                        val tree = document.layerTree
                                        val selectedId = active.layerId
                                        val leaf = selectedId?.let { tree?.node(it) as? ProLayerNode.Layer }
                                        val baseId = selectedId?.let { tree?.adjacentClipBase(it) }
                                        val canClip = active.kind != ProLayerKind.ADJUSTMENT && if (tree == null) {
                                            document.layers.getOrNull(selected - 1)?.kind?.let {
                                                it != ProLayerKind.ADJUSTMENT
                                            } == true
                                        } else baseId != null && document.layers.firstOrNull {
                                            it.layerId == baseId
                                        }?.kind != ProLayerKind.ADJUSTMENT
                                        val canRelease = leaf?.clippingBase != null &&
                                            tree?.releaseClippingFrom(leaf.id) != null
                                        ProLayerTopologyActions(
                                            locked = leaf?.locked == true,
                                            canChangeLock = available && (tree == null ||
                                                selectedId?.let(tree::canChangeLock) == true),
                                            clipActive = leaf?.clippingBase != null,
                                            canChangeClip = available && (if (leaf?.clippingBase != null) canRelease else canClip),
                                            onLock = {
                                                editLayerTopology(active) { _, layout, id ->
                                                    val current = layout.node(id) as? ProLayerNode.Layer
                                                    current?.let { layout.lock(id, !it.locked) }
                                                }
                                            },
                                            onClip = {
                                                editLayerTopology(active) { model, layout, id ->
                                                    val current = layout.node(id) as? ProLayerNode.Layer
                                                    if (current?.clippingBase != null) layout.releaseClippingFrom(id)
                                                    else {
                                                        val base = layout.adjacentClipBase(id)
                                                        if (base == null || active.kind == ProLayerKind.ADJUSTMENT ||
                                                            model.layers.firstOrNull { it.layerId == base }?.kind == ProLayerKind.ADJUSTMENT
                                                        ) null else layout.clipTo(id, base)
                                                    }
                                                }
                                            }
                                        )
                                    }
                                    val selectedTarget = activeGroup?.let { ProHierarchyTarget.Group(it.id) }
                                        ?: active?.layerId?.let { ProHierarchyTarget.Leaf(it) }
                                    if (selection != null && !showArrangement && selection.targets.isNotEmpty()) {
                                        key(sliderControl, selection) {
                                            TextButton(
                                                enabled = available,
                                                onClick = {
                                                    if (grouping === selection) openEffectActions(
                                                        selection.targets.mapTo(mutableSetOf()) { it.id }, selection
                                                    )
                                                },
                                                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-actions-multi")
                                            ) { Text("Apply saved action…") }
                                        }
                                    }
                                    if (selection != null && showArrangement) {
                                        val ids = selection.targets.mapTo(mutableSetOf()) { it.id }
                                        key(sliderControl, selection) {
                                            ProArrangementPanel(
                                                count = ids.size,
                                                available = available,
                                                busy = arrangementRequest != null,
                                                unavailable = ProLayerArrangement.unavailable(selection.editable, ids),
                                                onAction = { action -> beginArrangement(selection, action) },
                                                onBack = {
                                                    if (ownsDocumentDeck() && grouping === selection) showArrangement = false
                                                }
                                            )
                                        }
                                    } else ProHierarchyPanel(
                                        document = selection?.editable ?: document,
                                        selected = selectedTarget,
                                        groupingSelection = selection?.targets,
                                        visibilityActionOwner = selection?.visibilityActionOwner,
                                        enabled = available,
                                        onSelect = ::selectHierarchy,
                                        onStartGrouping = ::startGrouping,
                                        onToggleGrouping = ::toggleGrouping,
                                        onCancelGrouping = {
                                            if (ownsDocumentDeck() && grouping?.original === document) grouping = null
                                        },
                                        onGroupSelected = ::createGroup,
                                        onSetSelectedVisibility = { visible ->
                                            selection?.let { setSelectedVisibility(it, visible) }
                                        },
                                        onArrangeSelection = {
                                            if (ownsDocumentDeck() && grouping === selection &&
                                                selection?.targets?.size?.let { it >= 2 } == true) {
                                                showArrangement = true
                                                notice = ""
                                            }
                                        },
                                        onRenameGroup = { group ->
                                            groupEdit(group.id)?.let { target ->
                                                val model = target.original.layerTree?.node(group.id) as? ProLayerNode.Group
                                                if (model != null) renameGroup = target to model.name
                                            }
                                        },
                                        onGroupOpacity = ::changeGroupOpacity,
                                        onGroupOpacityFinished = ::finishGroupOpacity,
                                        onSetGroupLocked = { group, locked ->
                                            groupEdit(group.id)?.let { target ->
                                                applyGroupEdit(target) { it.lock(group.id, locked) }
                                            }
                                        },
                                        onSetGroupVisibility = { group, expected ->
                                            if (section == ProSection.LAYERS && grouping == null && groupOpacityEdit == null) {
                                                groupEdit(group.id)?.let { target ->
                                                    if (target.original.layerTree?.node(group.id) === expected) {
                                                        if (applyGroupEdit(target) { it.groupVisibility(group.id, !expected.visible) }) {
                                                            finishedOutput = false
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        onUngroup = { group ->
                                            groupEdit(group.id)?.let { target ->
                                                if (applyGroupEdit(target) { it.ungroup(group.id) }) clearToolDrafts()
                                            }
                                        },
                                        onGroupCompositing = { group, compositing ->
                                            groupEdit(group.id)?.let { target ->
                                                applyGroupEdit(target) { it.groupCompositing(group.id, compositing) }
                                            }
                                        },
                                        onGroupMove = ::moveOwnedGroup,
                                        onGroupOffset = { group ->
                                            if (section == ProSection.LAYERS && grouping == null && groupOpacityEdit == null) {
                                                groupEdit(group.id)?.let { target ->
                                                    if (ProLayerArrangement.canOffsetGroup(target.original, target.id)) {
                                                        groupOffset = target
                                                    }
                                                }
                                            }
                                        },
                                        onLayerParentMove = ::reparentOwnedLayer,
                                        onVisibility = { layer ->
                                            if (ownsDocumentDeck() && grouping == null) {
                                                toggleLayerVisibility(document.indexOfLayerId(layer.id))
                                            }
                                        },
                                        groupOpacityDraft = visibleGroupEdit?.second,
                                        thumbnail = { layer ->
                                            ProLayerThumbnail(layer, available, Triple(ownerId, saveTarget.workId, sourceRevision))
                                        }
                                    ) {
                                        ProLayerList(document, selected, available, onSelect = { index ->
                                            if (ownsDocumentDeck()) selectLayer(index)
                                        }, onVisibility = { index ->
                                            if (ownsDocumentDeck()) toggleLayerVisibility(index)
                                        }, thumbnailWorkKey = Triple(ownerId, saveTarget.workId, sourceRevision))
                                    }
                                    if (selection != null && !showArrangement && selection.targets.size == 2) {
                                        val reviewedHistory = history
                                        key(sliderControl, selection) {
                                            ProRectangleBooleanPanel(
                                                document = selection.editable,
                                                ids = selection.targets.mapTo(mutableSetOf()) { it.id },
                                                enabled = available,
                                                onApply = applyBoolean@{ plan, operation ->
                                                    if (!ownsDocumentDeck() || grouping !== selection || showArrangement ||
                                                        selection.original !== latestDocument || history !== reviewedHistory)
                                                        return@applyBoolean false
                                                    val next = ProRectangleBoolean.apply(plan, selection.editable, operation)
                                                        ?: return@applyBoolean false
                                                    val index = next.indexOfLayerId(requireNotNull(plan.lower.layerId))
                                                    if (index < 0 || !commit(next, nextSelection = index))
                                                        return@applyBoolean false
                                                    selected = index
                                                    clearToolDrafts()
                                                    activeGroupId = null
                                                    finishedOutput = false
                                                    true
                                                }
                                            )
                                        }
                                    }
                                    if (active != null && selection == null && canEditLayer(selected)) {
                                        val actionsOwner = layerEditOwner(active)
                                        fun withListTarget(action: (ProLayerEditOwner) -> Unit) {
                                            if (actionsOwner != null && ownsActiveDeck() && !showAdd &&
                                                ownsLayerEdit(actionsOwner)) action(actionsOwner)
                                        }
                                        key(sliderControl) {
                                            // Keep every action reachable through the deck's vertical scroll.
                                            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                                                horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                                TextButton(enabled = available, onClick = {
                                                    withListTarget { rename = it to it.layer.name }
                                                }) { Text("Rename") }
                                                if (active.kind == ProLayerKind.IMAGE) {
                                                    val relinkTyped = active.precisionPng16 != null && typedRelinkAvailable
                                                    val linked = active.originalIdentity != null
                                                    val canBind = relinkTyped || if (linked) !linkedPortableLineage else
                                                        active.compoundMask == null && active.paintedMask?.linkedSelection == null
                                                    TextButton(enabled = available && canBind, onClick = {
                                                        withListTarget {
                                                            val original = it.layer.originalIdentity
                                                            if (relinkTyped) {
                                                                requestDeparture(ProDestination.RelinkTypedOriginal(it.layer))
                                                            } else if (original == null) {
                                                                requestDeparture(ProDestination.ReplaceImage(it.index, it.layer))
                                                            } else {
                                                                requestDeparture(ProDestination.RelinkOriginal(
                                                                    requireNotNull(it.layer.layerId), original))
                                                            }
                                                        }
                                                    }) { Text(if (linked || relinkTyped) "Relink original…" else "Replace image", color = EditorWhite) }
                                                }
                                                val moveTree = document.layerTree
                                                val moveId = active.layerId
                                                val moves = when {
                                                    !available || actionsOwner == null || !ownsDocumentDeck() ||
                                                        !ownsLayerEdit(actionsOwner) -> null
                                                    moveTree == null -> (selected > 0) to (selected < document.layers.lastIndex)
                                                    moveId == null || moveTree.paintOrder.getOrNull(selected) != moveId -> null
                                                    else -> remember(moveTree, moveId) {
                                                        (moveTree.move(moveId, -1) != null) to (moveTree.move(moveId, 1) != null)
                                                    }
                                                }
                                                TextButton(enabled = moves?.first == true,
                                                    onClick = { withListTarget { moveSelectedLayer(-1) } }) {
                                                    Text("↓ Behind", color = EditorWhite)
                                                }
                                                TextButton(enabled = moves?.second == true,
                                                    onClick = { withListTarget { moveSelectedLayer(1) } }) {
                                                    Text("↑ Above", color = EditorWhite)
                                                }
                                                if (active.kind != ProLayerKind.TEXT) TextButton(
                                                    enabled = available && document.layers.size < ProMath.MAX_LAYERS,
                                                    onClick = { withListTarget { duplicateSelectedLayer() } }) {
                                                    Text("Duplicate", color = EditorWhite)
                                                }
                                                TextButton(enabled = available,
                                                    onClick = { withListTarget { deleteSelectedLayer() } }) {
                                                    Text("Remove layer", color = Color(0xFFFF9D9D))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            if (section == ProSection.CANVAS) {
                                if (ProMath.sizedBlankCanvas(document)) {
                                    val size = requireNotNull(document.canvasSize)
                                    TextButton(onClick = {
                                        if (ownsDocumentDeck()) canvasSizeEdit =
                                            ProCanvasSizeEdit(document, saveTarget.workId, contentRevision)
                                    }, enabled = available, modifier = Modifier.testTag("pro-blank-canvas-size")) {
                                        Text("Canvas size · ${size.width} × ${size.height}")
                                    }
                                }
                                if (active == null) TextButton(enabled = available, onClick = ::openLayerCreation) {
                                    Text("+ Add layer", color = EditorMint)
                                }
                                ProCanvasProperties(document, available) { updated ->
                                    if (!ownsDocumentDeck()) return@ProCanvasProperties
                                    if (document.linkedFinishes.isNotEmpty() &&
                                        updated.canvasAspectRatio != document.canvasAspectRatio) {
                                        notice = "Canvas proportions are kept with linked Regular edits."
                                        return@ProCanvasProperties
                                    }
                                    val creating = document.layers.isEmpty() &&
                                        (history.undo + history.redo).none { it.document.layers.isNotEmpty() }
                                    commit(if (creating) updated.copy(sourceCanvasSetup = ProCanvasSetup.from(updated))
                                        else updated)
                                }
                                if (ProCanvasExtent.supportsLayers(document)) {
                                    val size = requireNotNull(document.canvasSize)
                                    TextButton(onClick = {
                                        if (ownsDocumentDeck()) canvasSizeEdit =
                                            ProCanvasSizeEdit(document, saveTarget.workId, contentRevision)
                                    }, enabled = available, modifier = Modifier.heightIn(min = 48.dp)
                                        .testTag("pro-layered-canvas-size")) {
                                        Text("Canvas extent · ${size.width} × ${size.height}")
                                    }
                                }
                                val supportsImageSize = remember(document, exportPixelBudget) {
                                    ProImageSize.canResize(document, exportPixelBudget)
                                }
                                if (supportsImageSize) {
                                    val size = requireNotNull(document.canvasSize)
                                    TextButton(onClick = {
                                        if (ownsDocumentDeck()) canvasSizeEdit =
                                            ProCanvasSizeEdit(document, saveTarget.workId, contentRevision, resample = true)
                                    }, enabled = available, modifier = Modifier.heightIn(min = 48.dp)
                                        .testTag("pro-image-size")) {
                                        Text("Image size · ${size.width} × ${size.height}")
                                    }
                                }
                            }
                            if (active == null && section != ProSection.LAYERS && section != ProSection.CANVAS) {
                                if (activeGroup != null && section == ProSection.MASK) {
                                    val foreground = groupMaskInForeground()
                                    key(activeGroup.id, foreground) {
                                        val mounted = remember { mutableStateOf(true) }
                                        DisposableEffect(mounted) { onDispose { mounted.value = false } }
                                        val positionTarget = ProGroupEdit(document, activeGroup.id, saveTarget.workId, contentRevision)
                                        val ownsControls = {
                                            mounted.value && foreground && groupMaskInForeground() &&
                                                activeGroupId == activeGroup.id && latestDocument.layerTree?.node(activeGroup.id) === activeGroup
                                        }
                                        val ownsBasePosition = remember(sliderControl, activeGroup.id, ownerId) {
                                            {
                                                ownsControls() && ownsGroupEdit(positionTarget) && !groupMaskPainting &&
                                                    groupMaskStroke == null && groupDensityEdit == null &&
                                                    groupMaskCopy.request == null
                                            }
                                        }
                                        ProGroupMaskWorkspace(activeGroup, document, artboardSize, available && foreground,
                                            groupMaskCopy, groupMaskControls(activeGroup, ownsControls), ownsBasePosition)
                                    }
                                } else if (activeGroup != null && section == ProSection.PIXEL) {
                                    val group = activeGroup
                                    val groupTarget = ProGroupEdit(document, group.id, saveTarget.workId, contentRevision)
                                    val effectOwner = ProEffectOwner(ProEffectScope.GROUP_OUTPUT, group.id)
                                    val target = ProOrderedEffectsTarget(ownerId, saveTarget.workId,
                                        effectOwner, contentRevision, sourceRevision)
                                    val unavailable = when {
                                        group.compositing != ProGroupCompositing.ISOLATED ->
                                            "Set the group to Isolated in Layers to add effects."
                                        document.layerTree?.canEdit(group.id) != true ->
                                            "Unlock this group in Layers to edit its effects."
                                        else -> null
                                    }
                                    val effects = group.effectStack?.effects.orEmpty()

                                    fun selectedGroupEffect(): String? = selectedOrderedEffect?.takeIf { id ->
                                        effects.any { it.id == id }
                                    } ?: effects.firstOrNull()?.id

                                    fun ownsGroupActions(request: ProOrderedEffectsTarget): Boolean =
                                        target == request && section == ProSection.PIXEL &&
                                            composedOrderedEffectsEpoch == orderedEffectsEpoch &&
                                            ownsDocumentDeck() && ownsGroupEdit(groupTarget) &&
                                            latestDocument.layerTree?.canEdit(group.id) == true &&
                                            latestDocument.layerTree?.node(group.id) === group

                                    fun ownsGroupEffects(request: ProOrderedEffectsTarget): Boolean =
                                        unavailable == null && ownsGroupActions(request)

                                    fun changeGroupStack(
                                        request: ProOrderedEffectsTarget,
                                        edit: (ProEffectStack) -> ProEffectStack?
                                    ): Boolean {
                                        if (!ownsGroupEffects(request)) return false
                                        val before = group.effectStack ?: ProEffectStack(effectOwner)
                                        val next = edit(before) ?: return false
                                        return applyGroupEdit(groupTarget) {
                                            val updated = it.groupEffectStack(group.id,
                                                next.takeIf { stack -> stack.effects.isNotEmpty() }) ?: return@applyGroupEdit null
                                            if (next.effects.any { effect -> effect.groupShadowSoftness > 0 } &&
                                                !ProRaster.supportsGroupExpandingEffectComposition(
                                                    groupTarget.original.withLayerTree(updated)
                                                )) {
                                                notice = "This group composition exceeds the current rendering budget."
                                                null
                                            } else updated
                                        }
                                    }

                                    fun addGroupEffect(
                                        request: ProOrderedEffectsTarget,
                                        kind: ProPixelEffect,
                                        bevel: Boolean = false,
                                        shadow: Boolean = false,
                                        stroke: Boolean = false
                                    ) {
                                        if (!ownsGroupEffects(request) ||
                                            latestDocument.effectInstanceCount() >= ProMath.MAX_EFFECT_INSTANCES) return
                                        val artboard = ProMath.intendedCanvasSize(latestDocument)
                                        if (shadow && !ProRaster.supportsGroupShadow(artboard) ||
                                            stroke && !ProRaster.supportsGroupStroke(artboard)) return
                                        val effect = ProEffectInstance(
                                            java.util.UUID.randomUUID().toString(), kind,
                                            amount = when {
                                                shadow -> ProGroupShadow.amount(ProGroupShadow.DEFAULT_DISTANCE)
                                                stroke -> ProGroupStroke.amount(ProGroupStroke.DEFAULT_WIDTH)
                                                else -> .5f
                                            },
                                            groupInsetBevel = bevel, groupShadow = shadow,
                                            groupOuterStroke = if (stroke) ProGroupStrokeColor.BLACK else null
                                        )
                                        if (changeGroupStack(request) { it.append(effect) }) {
                                            selectedOrderedEffect = effect.id
                                        }
                                    }

                                    fun updateGroupEffect(
                                        request: ProOrderedEffectTarget,
                                        edit: (ProEffectInstance) -> ProEffectInstance
                                    ): Boolean {
                                        if (selectedGroupEffect() != request.effectId) return false
                                        return changeGroupStack(request.layer) { stack ->
                                            stack.effects.singleOrNull { it.id == request.effectId }
                                                ?.let { stack.replace(edit(it)) }
                                        }
                                    }

                                    ProToolDeckContent {
                                        val maskEditor = shownGroupFilter?.takeIf { it.groupId == group.id }
                                        if (maskEditor != null) {
                                            ProGroupFilterPanel(document, group, maskEditor,
                                                available && unavailable == null, groupFilterInspection != null,
                                                owns = { ownsGroupEffects(target) && ownsGroupFilterEditor(maskEditor) },
                                                commit = { commit(it) }, close = { closeEffectMask() },
                                                failed = { notice = "This project cannot store another effect mask edit." })
                                        } else {
                                        TextButton(enabled = available && document.layerTree?.canEdit(group.id) == true,
                                            onClick = { if (ownsGroupActions(target)) openEffectActions(setOf(group.id), group = group) },
                                            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-actions-open")) {
                                            Text("Saved actions")
                                        }
                                        ProOrderedEffectsPanel(
                                            target = target,
                                            layerName = group.name,
                                            stack = group.effectStack,
                                            selectedId = selectedGroupEffect(),
                                            enabled = available,
                                            canAdd = document.effectInstanceCount() < ProMath.MAX_EFFECT_INSTANCES,
                                            unavailable = unavailable,
                                            onAdd = { request, kind ->
                                                if (kind.supportsIsolatedGroupOutput()) addGroupEffect(request, kind)
                                            },
                                            onAddInsetBevel = { request ->
                                                addGroupEffect(request, ProPixelEffect.NONE, bevel = true)
                                            },
                                            onAddGroupShadow = if (ProRaster.supportsGroupShadow(nativeArtboardSize)) {
                                                { request -> addGroupEffect(request, ProPixelEffect.NONE, shadow = true) }
                                            } else null,
                                            onAddGroupOuterStroke = if (ProRaster.supportsGroupStroke(nativeArtboardSize)) {
                                                { request -> addGroupEffect(request, ProPixelEffect.NONE, stroke = true) }
                                            } else null,
                                            onGroupMask = { request ->
                                                if (selectedGroupEffect() == request.effectId && ownsGroupEffects(request.layer)) {
                                                    openGroupFilterMask(group, request.effectId)
                                                }
                                            },
                                            onSelect = { request ->
                                                if (ownsGroupEffects(request.layer) && effects.any { it.id == request.effectId }) {
                                                    selectedOrderedEffect = request.effectId
                                                }
                                            },
                                            onEnabled = { request, enabled ->
                                                updateGroupEffect(request) { it.copy(enabled = enabled) }
                                            },
                                            onApplyGroupSettings = { request, settings ->
                                                settings.id == request.effectId && updateGroupEffect(request) {
                                                    it.copy(strength = settings.strength, amount = settings.amount,
                                                        groupBevelLight = settings.groupBevelLight,
                                                        groupOuterStroke = settings.groupOuterStroke,
                                                        groupShadowSoftness = settings.groupShadowSoftness,
                                                        groupShadowColor = settings.groupShadowColor)
                                                }
                                            },
                                            onBrightnessRange = { request, range ->
                                                updateGroupEffect(request) { it.copy(brightnessRange = range) }
                                            },
                                            onMoveBefore = { request, peer ->
                                                if (selectedGroupEffect() == request.effectId) {
                                                    changeGroupStack(request.layer) { it.moveBefore(request.effectId, peer) }
                                                }
                                            },
                                            onRemove = { request ->
                                                if (selectedGroupEffect() == request.effectId &&
                                                    changeGroupStack(request.layer) { it.remove(request.effectId) }) {
                                                    selectedOrderedEffect = null
                                                }
                                            }
                                        )
                                        }
                                    }
                                } else Text("Choose or add a layer in Layers.", color = EditorMuted,
                                    modifier = Modifier.padding(horizontal = 12.dp))
                            }
                            if (active != null && section != ProSection.LAYERS &&
                                section != ProSection.CANVAS && !canEditLayer(selected)) {
                                Text("Unlock this layer or its group in Layers to edit it.", color = EditorMuted,
                                    modifier = Modifier.padding(horizontal = 12.dp))
                            }
                            if (active != null && shownColorRangeRefinement != null) {
                                val review = shownColorRangeRefinement
                                val filter = review.target as? ProColorRangeRefinementTarget.Filter
                                ProColorRangeRefinementPanel(
                                    layerName = if (filter == null) active.name else "${filter.effect.label} · ${active.name}",
                                    spec = review.spec, after = review.after,
                                    ready = review.changed && layerEditFrame?.draft === review.draft,
                                    verifying = colorRangeRefinementApply === review, enabled = available,
                                    message = review.error,
                                    onSpec = { stageColorRangeRefinement(review, it) },
                                    onCompare = { compareColorRangeRefinement(review, it) },
                                    onApply = { confirmColorRangeRefinement(review) },
                                    onCancel = {
                                        if (colorRangeRefinementReview === review &&
                                            (filter == null || filterRefinementDeckAvailable())) closeColorRangeRefinement()
                                    },
                                    title = if (filter == null) "Refine Color range" else "Refine effect range",
                                    canClear = filter == null
                                )
                            } else if (active != null && canEditLayer(selected)) when (section) {
                            ProSection.MOVE -> ProToolDeckContent {
                                val owner = advancedTransformOwner?.takeIf { ownsLayerEdit(it) }
                                val advancedDraft = layerEditDraft?.takeIf { it.owner === owner }
                                if (owner != null) {
                                    ProAdvancedLayerTransform(advancedLayerControls(owner, advancedDraft), available)
                                } else if (active.kind == ProLayerKind.DRAWING ||
                                    active.kind == ProLayerKind.ADJUSTMENT) {
                                    Text("Use Transform on image or shape layers. Paint directly on a paint layer.",
                                        color = EditorMuted, fontSize = 12.sp,
                                        modifier = Modifier.padding(horizontal = 14.dp))
                                } else if (!active.visible) {
                                    Text("Show this layer in Layers before transforming it.",
                                        color = EditorMuted, fontSize = 12.sp,
                                        modifier = Modifier.padding(horizontal = 14.dp))
                                } else {
                                    val shown = panelLayer ?: active
                                    if (active.opacity == 0f) {
                                        Text("This layer has 0% opacity. Open Layer properties and raise Opacity to use Transform.",
                                            color = EditorMuted, fontSize = 12.sp,
                                            modifier = Modifier.padding(horizontal = 14.dp).testTag("pro-transform-opacity-help"))
                                        TextButton(enabled = available, onClick = ::openLayerProperties) {
                                            Text("Layer properties")
                                        }
                                    }
                                    Row(Modifier.horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 9.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        ProTransform.entries.forEach { option ->
                                            DockChip(option.title, transform == option,
                                                enabled = available && active.opacity > 0f) {
                                                if (option != transform && ownsActiveDeck()) {
                                                    cancelDeckSlider()
                                                    transform = option
                                                }
                                            }
                                        }
                                        DockChip("Center on canvas", false,
                                            enabled = available && active.opacity > 0f) {
                                            val already = active.x == .5f && active.y == .5f
                                            changeLayer { it.copy(x = .5f, y = .5f) }
                                            notice = if (already) "Layer already centered."
                                                else "Layer centered on canvas."
                                        }
                                    }
                                    val value = when (composedTransform) {
                                        ProTransform.SIZE -> shown.scale
                                        ProTransform.HORIZONTAL -> shown.x
                                        ProTransform.VERTICAL -> shown.y
                                        ProTransform.ROTATE -> shown.rotationDegrees
                                    }
                                    val range = when (composedTransform) {
                                        ProTransform.SIZE -> .1f..2f
                                        ProTransform.ROTATE -> -180f..180f
                                        else -> 0f..1f
                                    }
                                    key(composedTransform) {
                                        Slider(value = value.coerceIn(range.start, range.endInclusive),
                                            enabled = available && active.opacity > 0f,
                                            valueRange = range, onValueChange = { x ->
                                                changeLayer({ layer -> when (composedTransform) {
                                                    ProTransform.SIZE -> layer.copy(scale = x)
                                                    ProTransform.HORIZONTAL -> layer.copy(x = x)
                                                    ProTransform.VERTICAL -> layer.copy(y = x)
                                                    ProTransform.ROTATE -> layer.copy(rotationDegrees = x)
                                                } }, sliding = true)
                                            }, onValueChangeFinished = ::finishSlider,
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                                    }
                                    TextButton(enabled = available && active.opacity > 0f, onClick = {
                                        preciseTarget = layerEditOwner(active)
                                    }) { Text("Precise transform") }
                                    ProLayerTransformActions(active, document.canvasAspectRatio,
                                        enabled = available && active.opacity > 0f && canEditLayer(selected),
                                        allowFixedPerspective = active.paintedMask?.attachment?.linked == false &&
                                            ProLayerPrecision.supportsPerspective(document, active),
                                        onAdvanced = {
                                            if (ownsDocumentDeck()) {
                                                cancelDeckSlider()
                                                advancedTransformOwner = layerEditOwner(active)
                                                notice = ""
                                            }
                                        }, onFlip = ::flipFilterPhoto)
                                    ProTransformViewOptions(
                                        snap = moveGuideSnap, rulers = artboardRulers,
                                        snapEnabled = available && active.opacity > 0f && layerEditDraft == null,
                                        rulersEnabled = available && layerEditDraft == null,
                                        onToggleSnap = {
                                            if (ownsDocumentDeck() && layerEditDraft == null) moveGuideSnap = !moveGuideSnap
                                        },
                                        onToggleRulers = {
                                            if (ownsDocumentDeck() && layerEditDraft == null) artboardRulers = !artboardRulers
                                        }
                                    )
                                }
                            }
                            ProSection.STYLE -> ProToolDeckContent {
                                val vector = active.cubicPath
                                val backdropGradient = active.backdropGradient
                                val shape = active.edits.creative.shapes.firstOrNull()
                                    ?.takeIf { active.kind == ProLayerKind.SHAPE }
                                fun editShape(update: (ShapeOverlay) -> ShapeOverlay) {
                                    if (shape == null) return
                                    changeLayer { item -> item.copy(edits = item.edits.copy(
                                        creative = item.edits.creative.copy(shapes = listOf(update(shape)))
                                    )) }
                                }
                                if (vector != null) {
                                    val styleOwner = remember(document, ownerId, saveTarget.workId,
                                        composedContentRevision, session.contentRevision, vector.layerId, vector.id) { Any() }
                                    ProCubicPathPanel(active, panelLayer?.cubicPath ?: vector, composedCubicEditing,
                                        enabled = available && active.visible && active.opacity > 0f,
                                        styleOwner = styleOwner,
                                        onBeginStyle = {
                                            if (!ownsDocumentDeck() || active.cubicPath !== vector ||
                                                cubicBooleanDraft?.let(::ownsCubicBoolean) == true) false else {
                                                cancelGesture()
                                                cubicEditing = null
                                                true
                                            }
                                        },
                                        onStroke = { stroke ->
                                            updateCubicStyle(vector) { it.withStyle(it.style.copy(stroke = stroke)) }
                                        },
                                        onGradient = { gradient ->
                                            updateCubicStyle(vector) {
                                                it.withStyle(it.style.copy(fillArgb = null, gradientFill = gradient))
                                            }
                                        },
                                        onEditing = { next ->
                                            if (ownsDocumentDeck() && cubicBooleanDraft?.let(::ownsCubicBoolean) != true &&
                                                (next == null || next.node(vector) != null)) {
                                                cancelGesture()
                                                cubicEditing = next
                                            }
                                        },
                                        onClosed = { id, closed ->
                                            updateCubicStyle(vector) { it.setClosed(id, closed) }
                                        },
                                        onSolidFill = { argb ->
                                            updateCubicStyle(vector) {
                                                it.withStyle(it.style.copy(fillArgb = argb, gradientFill = null))
                                            }
                                        },
                                        onClearHandle = { editing ->
                                            if (cubicEditing == editing && editing.part != ProCubicPointPart.ANCHOR) {
                                                val handle = if (editing.part == ProCubicPointPart.INCOMING)
                                                    ProCubicHandle.INCOMING else ProCubicHandle.OUTGOING
                                                updateCubicStyle(vector) { it.moveHandle(editing.target, handle, null) }
                                            }
                                        },
                                        onSplit = { editCubicTopology(vector, it, split = true) },
                                        onRemoveNode = { editCubicTopology(vector, it, split = false) },
                                        onRemoveContour = { removeCubicContour(vector, it) },
                                        onReverseContour = { target ->
                                            if (cubicEditing === target && cubicGesture == null &&
                                                target.part == ProCubicPointPart.ANCHOR && target.node(vector) != null) {
                                                updateCubicStyle(vector) { it.reverseClosedContour(target.target.contourId) }
                                            }
                                        },
                                        onFillRule = { rule ->
                                            if (cubicGesture == null) updateCubicStyle(vector) {
                                                if (it.style.hasFill && it.contours.count { contour -> contour.closed } > 1) {
                                                    it.withStyle(it.style.copy(fillRule = rule))
                                                } else it
                                            }
                                        },
                                        booleanDraft = composedCubicBoolean,
                                        booleanControlsInForeground = booleanControlsInForeground(),
                                        onBeginBoolean = { contourId, addOutline ->
                                            beginCubicBoolean(active, vector, contourId, addOutline)
                                        },
                                        onChooseBoolean = { draft, kind ->
                                            if (ownsCubicBoolean(draft) && draft.kind != kind) {
                                                cubicBooleanDraft = draft.copy(kind = kind)
                                            }
                                        },
                                        onChooseBooleanKeep = { draft, contourId ->
                                            if (ownsCubicBoolean(draft) && draft.kind == ProCubicBooleanKind.DIFFERENCE &&
                                                draft.operands.any { it.id == contourId }) {
                                                cubicBooleanDraft = draft.copy(keepId = contourId)
                                            }
                                        },
                                        onApplyBoolean = ::applyCubicBoolean,
                                        onCancelBoolean = { if (ownsCubicBoolean(it)) cubicBooleanDraft = null },
                                        onClearBoolean = { updateCubicStyle(vector) { it.clearBoolean() } })
                                } else if (backdropGradient != null) {
                                    key(document, ownerId, saveTarget.workId, composedContentRevision,
                                        session.contentRevision, active.layerId) {
                                        ProBackdropGradientEditor(backdropGradient, available, onApply = { value ->
                                            val owner = layerEditOwner(active)
                                            if (owner != null && section == ProSection.STYLE &&
                                                ownsDocumentDeck() && value != backdropGradient) {
                                                commit(withEditedLayer(owner, active.copy(backdropGradient = value)))
                                            }
                                        })
                                    }
                                } else if (shape != null) {
                                    Text("Drag to move. Use the square to resize and the circle to rotate.",
                                        color = EditorMuted, fontSize = 12.sp,
                                        modifier = Modifier.padding(horizontal = 13.dp))
                                    TextButton(enabled = available && active.visible && active.opacity > 0f, onClick = {
                                        preciseTarget = layerEditOwner(active)
                                    }) { Text("Precise transform") }
                                    Row(Modifier.horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 9.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        ShapeKind.entries.forEach { kind ->
                                            DockChip(kind.label, shape.kind == kind) {
                                                editShape { it.copy(kind = kind) }
                                            }
                                        }
                                        DockChip("Filled", shape.filled) {
                                            editShape { it.copy(filled = !it.filled) }
                                        }
                                    }
                                    ProColorPalette(shape.color) { color -> editShape { it.copy(color = color) } }
                                } else {
                                    TextButton(enabled = available && document.layers.size < ProMath.MAX_LAYERS,
                                        onClick = ::openLayerCreation) {
                                        Text("Add shape layer", color = EditorMint)
                                    }
                                }
                            }
                            ProSection.PAINT -> ProToolDeckContent {
                                if (active.kind == ProLayerKind.DRAWING && (!active.visible || active.opacity <= 0f)) {
                                    Text("Show this paint layer and raise its opacity to paint or erase.",
                                        color = EditorMuted, fontSize = 12.sp,
                                        modifier = Modifier.padding(horizontal = 13.dp))
                                } else if (active.kind == ProLayerKind.DRAWING) {
                                    val paintOwner = layerEditOwner(active)
                                    val paintAvailable = available && paintOwner != null
                                    val paintStripScroll = rememberScrollState()
                                    val paintHistoryScroll = rememberScrollState()
                                    key(paintAvailable, sliderControl) {
                                        val paintLive = rememberProPaintGate(paintAvailable, sliderControl)
                                        fun ownsPaint(): Boolean =
                                            paintLive() && ownsDocumentDeck() &&
                                                paintOwner != null && ownsLayerEdit(paintOwner)

                                        Row(Modifier.horizontalScroll(paintStripScroll).padding(horizontal = 9.dp),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            DockChip("Paint", !eraserMode, enabled = paintAvailable) {
                                                if (ownsPaint()) eraserMode = false
                                            }
                                            DockChip("Eraser", eraserMode, enabled = paintAvailable,
                                                bindAccessibilityAction = false, modifier = Modifier.heightIn(min = 48.dp)) {
                                                if (ownsPaint()) eraserMode = true
                                            }
                                            DockChip("Brush dynamics", brushDynamicsEnabled, enabled = paintAvailable,
                                                bindAccessibilityAction = false, modifier = Modifier.heightIn(min = 48.dp)) {
                                                if (ownsPaint()) brushDynamicsEnabled = !brushDynamicsEnabled
                                            }
                                        }
                                        Text(if (eraserMode)
                                            "Erase pixels from " + active.name + "."
                                            else "Paint on " + active.name + ". Hold a canvas color to sample it.",
                                            color = EditorMuted, fontSize = 12.sp,
                                            modifier = Modifier.padding(horizontal = 13.dp))
                                        if (!eraserMode) ProColorPalette(brushColor, paintAvailable, ::ownsPaint) {
                                            brushColor = it
                                        }
                                        SingleAdjustment("Brush size", brushSize * 100, .3f, 8f, paintAvailable,
                                            onReset = { if (ownsPaint()) brushSize = .012f },
                                            onChange = { if (ownsPaint()) brushSize = it / 100 },
                                            onFinished = {}, valueSuffix = "%")
                                        if (!eraserMode || brushDynamicsEnabled) SingleAdjustment(
                                            if (eraserMode) "Eraser strength" else "Brush opacity",
                                            brushOpacity * 100, 1f, 100f, paintAvailable,
                                            onReset = { if (ownsPaint()) brushOpacity = 1f },
                                            onChange = { if (ownsPaint()) brushOpacity = it / 100 },
                                            onFinished = {}, valueSuffix = "%")
                                        if (brushDynamicsEnabled) {
                                            ProBrushDynamicsDeck(brushSettings, brushSize, brushOpacity, brushColor, eraserMode,
                                                ProMath.intendedCanvasSize(document), paintAvailable, brushStylusTilt,
                                                onStylusTilt = { if (ownsPaint()) brushStylusTilt = it }) {
                                                if (ownsPaint()) brushSettings = it
                                            }
                                        }
                                        val editStrokes = paintAvailable && active.edits.creative.strokes.isNotEmpty()
                                        Row(Modifier.horizontalScroll(paintHistoryScroll).padding(horizontal = 9.dp)) {
                                            DockChip("Undo brush stroke", false, enabled = editStrokes) {
                                                if (ownsPaint()) changeLayer { item ->
                                                    item.keepBrushStrokes(item.edits.creative.strokes.size - 1)
                                                }
                                            }
                                            DockChip("Clear brush", false, enabled = editStrokes) {
                                                if (ownsPaint()) changeLayer { item -> item.keepBrushStrokes(0) }
                                            }
                                        }
                                    }
                                } else TextButton(
                                    enabled = available && document.layers.size < ProMath.MAX_LAYERS,
                                    onClick = ::openLayerCreation
                                ) { Text("Add paint layer", color = EditorMint) }
                            }
                            ProSection.SELECT -> ProToolDeckContent {
                                val rangeOwner = colorRangeOwner
                                if (showSavedColorRanges) {
                                    ProSavedColorRangesPanel(document.savedColorRanges,
                                        canSave = reviewedColorRange() != null,
                                        managing = rangeOwner == null,
                                        enabled = available && colorRangeNameEdit == null,
                                        checking = colorRangeRecall != null,
                                        message = colorRangeMessage,
                                        canRecall = { canRecallColorRange(it, shownColorRangeFrame) },
                                        onBack = { if (canUseSavedColorRanges()) closeSavedColorRanges() },
                                        onSave = {
                                            if (canUseSavedColorRanges() && colorRangeNameEdit == null && colorRangeRecall == null) {
                                                reviewedColorRange()?.let { colorRangeNameEdit = ProColorRangeNameEdit(it) }
                                            }
                                        },
                                        onRecall = ::recallColorRange,
                                        onDelete = ::deleteSavedColorRange)
                                } else if (rangeOwner != null) {
                                    val frame = shownColorRangeFrame
                                    fun canUseRangePanel(): Boolean =
                                        ownsDocumentDeck() && colorRangeOwner === rangeOwner
                                    ProColorRangePanel(
                                        layerName = active.name,
                                        settings = colorRangeSettings,
                                        operation = colorRangeOperation,
                                        sampleCount = colorRangePicks.size,
                                        selectedPixels = shownColorRange?.coverage?.selectedPixels,
                                        sourceReady = frame != null,
                                        busy = colorRangeApplying != null,
                                        overlay = colorRangeOverlay,
                                        message = colorRangeMessage,
                                        canApply = shownColorRange != null,
                                        onSettings = {
                                            if (canUseRangePanel()) {
                                                colorRangeMessage = null
                                                colorRangeSettings = it
                                            }
                                        },
                                        onOperation = {
                                            if (canUseRangePanel()) {
                                                colorRangeMessage = null
                                                colorRangeOperation = it
                                            }
                                        },
                                        onOverlay = { if (canUseRangePanel()) colorRangeOverlay = it },
                                        onRemoveLast = {
                                            if (canUseRangePanel()) {
                                                colorRangeMessage = null
                                                colorRangePicks = colorRangePicks.dropLast(1)
                                                if (colorRangePicks.isEmpty()) {
                                                    colorRangeOperation = ProColorRangeOperation.ADD
                                                    colorRangeSettings = colorRangeSettings.copy(inverted = false)
                                                    colorRangeOverlay = true
                                                }
                                            }
                                        },
                                        onApply = {
                                            if (frame != null && canUseRangePanel() && ownsColorRange(frame)) {
                                                colorRangeApplying = shownColorRange
                                            }
                                        },
                                        onSavedRanges = {
                                            if (canUseRangePanel()) {
                                                colorRangeMessage = null
                                                showSavedColorRanges = true
                                            }
                                        },
                                        onClose = { if (canUseRangePanel()) closeColorRange() }
                                    )
                                } else if (showRefinement) {
                                    val target = refinementTarget
                                    val base = selectionForRefinement
                                    val previewed = ownedRefinementPreview?.takeIf {
                                        coveragePreview?.first == it.recipe
                                    }
                                    TextButton(enabled = available, onClick = {
                                        if (ownsDocumentDeck()) closeRefinement()
                                    }) { Text("Back to selection") }
                                    ProSelectionRefinementPanel(
                                        target = target,
                                        layerName = active.name,
                                        state = target?.let {
                                            ProSelectionRefinementPanelState(it, refinementSpec, previewed?.spec,
                                                rendering = ownedRefinementPreview != null && previewed == null)
                                        },
                                        enabled = available,
                                        unavailable = if (target == null) "Select a shape on this artboard first." else null,
                                        onChange = { request, spec ->
                                            if (ownsRefinement(request) && refinementSpec != spec) {
                                                refinementPreview = null
                                                refinementSpec = spec
                                            }
                                        },
                                        onPreview = { request, spec ->
                                            if (ownsRefinement(request) && refinementSpec == spec && base != null) {
                                                val authored = ProAuthoredSelectionRefinement(request.artboard,
                                                    ProAuthoredSelectionStep.valueOf(spec.kind.name), spec.radiusPx)
                                                val recipe = if (base.hasCoverageCombinations) base.refineCoverage(authored)
                                                    else ProCompoundSelection(base.operations, authored)
                                                if (recipe != null) {
                                                    refinementPreview = ProRefinementPreview(request, spec, base, recipe)
                                                }
                                            }
                                        },
                                        onApply = { request, spec ->
                                            if (ownsRefinement(request) && refinementSpec == spec &&
                                                previewed != null && refinementPreview === previewed &&
                                                coveragePreview?.first == previewed.recipe) {
                                                compoundSelection = previewed.recipe
                                                closeRefinement()
                                                notice = "Selection refined."
                                            }
                                        },
                                        onRevert = { request ->
                                            if (ownsRefinement(request)) refinementPreview = null
                                        }
                                    )
                                } else if (polygonSelection != null) {
                                    val request = requireNotNull(polygonSelection)
                                    ProPolygonSelectionPanel(
                                        vertexCount = request.draft.vertices.size,
                                        error = request.error,
                                        enabled = available && ownsPolygon(request),
                                        onFinish = { finishPolygon(request) },
                                        onUndo = {
                                            if (polygonSelection === request && ownsPolygon(request)) {
                                                polygonSelection = request.copy(draft = request.draft.undo(), error = null)
                                            }
                                        },
                                        onCancel = { if (polygonSelection === request) polygonSelection = null }
                                    )
                                } else if (showSavedSelections) {
                                    val activeSelection = currentSelectionRecipe()
                                    ProSavedSelectionsPanel(document.savedSelections,
                                        activeSelection = activeSelection,
                                        enabled = available,
                                        onBack = {
                                            if (canUseSavedSelections()) showSavedSelections = false
                                        },
                                        onSave = { beginChannelEdit(null) },
                                        onRecall = { id ->
                                            if (canUseSavedSelections()) {
                                                document.savedSelections.recall(id)?.let { recipe ->
                                                    cancelGesture()
                                                    compoundSelection = recipe
                                                    draftSelection = null
                                                    selectionCombine = ProSelectionCombine.REPLACE
                                                    showSavedSelections = false
                                                    notice = "Saved selection recalled."
                                                }
                                            }
                                        },
                                        onCombine = { channel, mode ->
                                            if (activeSelection != null && canUseSavedSelections() &&
                                                currentSelectionRecipe() == activeSelection &&
                                                document.savedSelections.channels.any { it === channel } &&
                                                !cancelGesture()) {
                                                val next = activeSelection.combineSaved(channel.selection, mode)
                                                if (next != null) {
                                                    compoundSelection = next
                                                    draftSelection = null
                                                    showSavedSelections = false
                                                } else notice = "Undo a selection step to make room for this channel."
                                            }
                                        },
                                        onRename = ::beginChannelEdit,
                                        onReplace = { id ->
                                            if (canUseSavedSelections()) {
                                                val recipe = currentSelectionRecipe()
                                                val amended = recipe?.let { document.savedSelections.replace(id, it) }
                                                if (amended != null && (amended === document.savedSelections ||
                                                        commit(document.copy(savedSelections = amended)))) {
                                                    draftSelection = null
                                                    compoundSelection = ProCompoundSelection()
                                                    notice = "Saved selection replaced. Active selection cleared."
                                                }
                                            }
                                        },
                                        onDelete = { id ->
                                            if (canUseSavedSelections()) {
                                                document.savedSelections.delete(id)?.let {
                                                    commit(document.copy(savedSelections = it))
                                                }
                                            }
                                        }
                                    )
                                } else {
                                    FlowRow(Modifier.fillMaxWidth()) {
                                        TextButton(enabled = available, onClick = {
                                            if (ownsDocumentDeck()) {
                                                cancelGesture()
                                                showSavedSelections = true
                                            }
                                        }, modifier = Modifier.testTag("pro-saved-selections")) { Text("Saved selections") }
                                        if (document.savedColorRanges.ranges.isNotEmpty()) TextButton(
                                            enabled = available, onClick = {
                                                if (ownsDocumentDeck()) {
                                                    cancelGesture()
                                                    showSavedColorRanges = true
                                                }
                                            }, modifier = Modifier.testTag("pro-saved-color-ranges")
                                        ) { Text("Saved Color ranges") }
                                        if (active.kind == ProLayerKind.IMAGE) {
                                            TextButton(enabled = available && active.visible && active.opacity > 0f,
                                                onClick = { openColorRange(active) },
                                                modifier = Modifier.testTag("pro-color-range-open")) {
                                                Text("Color range")
                                            }
                                        }
                                    }
                                    val combined = compoundSelection
                                    if (combined != null) {
                                        if (combined.operations.isNotEmpty()) {
                                            FlowRow(Modifier.fillMaxWidth()) {
                                                TextButton(
                                                    enabled = available && canEditLayer(selected),
                                                    onClick = { invertCompoundSelection(active, combined) },
                                                    modifier = Modifier.heightIn(min = 48.dp).testTag("pro-selection-invert")
                                                ) { Text("Invert selection") }
                                                TextButton(
                                                    enabled = available && authoredArtboard != null &&
                                                        active.layerId != null && selectionForRefinement === combined,
                                                    onClick = {
                                                        if (ownsDocumentDeck() && compoundSelection === combined &&
                                                            selectionForRefinement === combined) {
                                                            cancelGesture()
                                                            refinementEpoch++
                                                            refinementPreview = null
                                                            val existing = if (combined.hasCoverageCombinations) {
                                                                combined.terminalCoverageRefinement
                                                            } else combined.refinement
                                                            refinementSpec = existing?.let {
                                                                ProSelectionRefinementSpec(
                                                                    ProSelectionRefinementKind.valueOf(it.step.name), it.radiusPx)
                                                            } ?: if (combined.hasCoverageCombinations) {
                                                                ProSelectionRefinementSpec(ProSelectionRefinementKind.FEATHER)
                                                            } else ProSelectionRefinementSpec()
                                                            showRefinement = true
                                                        }
                                                    }, modifier = Modifier.testTag("pro-selection-refinement-open")
                                                ) { Text("Refine selection") }
                                            }
                                        }
                                        ProCompoundSelectionPanel(combined, selectionKind, canvasSelectionCombine,
                                            enabled = available,
                                            onKind = { kind ->
                                                if (ownsActiveDeck()) {
                                                    cancelGesture()
                                                    selectionKind = kind
                                                }
                                            },
                                            onCombine = { mode ->
                                                if (ownsActiveDeck()) {
                                                    cancelGesture()
                                                    selectionCombine = mode
                                                }
                                            },
                                            onUndo = {
                                                if (ownsActiveDeck() && compoundSelection === combined) {
                                                    cancelGesture()
                                                    compoundSelection = combined.undoStep()
                                                }
                                            },
                                            onDiscard = {
                                                if (ownsActiveDeck() && compoundSelection === combined) {
                                                    cancelGesture()
                                                    compoundSelection = ProCompoundSelection()
                                                }
                                            },
                                            onApply = { applyCompoundSelection(active, artboardSize.first, artboardSize.second) },
                                            onLeave = {
                                                if (ownsActiveDeck() && compoundSelection === combined &&
                                                    combined.operations.isEmpty()) compoundSelection = null
                                            }
                                        )
                                        TextButton(enabled = available && active.visible && active.opacity > 0f,
                                            onClick = { beginPolygon(active, combined) },
                                            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-polygon-open")) {
                                            Text("Polygon")
                                        }
                                    } else {
                                        if (active.paintedMask == null &&
                                            (active.kind == ProLayerKind.IMAGE || active.kind == ProLayerKind.SHAPE)) {
                                            TextButton(enabled = available, onClick = ::startCompoundSelection,
                                                modifier = Modifier.testTag("pro-compound-selection-mode")) {
                                                Text("Combine shapes", color = EditorMint)
                                            }
                                        }
                                        ProSelectionPanel(
                                    layer = panelLayer ?: active,
                                    enabled = available,
                                    selectedKind = selectionKind,
                                    onKind = {
                                        if (ownsActiveDeck()) {
                                            selectionKind = it
                                            draftSelection = null
                                            selectionStart = null
                                            selectionBeforeDrag = null
                                        }
                                    },
                                    draft = draftSelection,
                                    onApply = {
                                        val selection = draftSelection
                                        val owner = layerEditOwner(active)
                                        if (active.liquify != null && ownsActiveDeck()) {
                                            notice = "Clear this photo’s Liquify strokes before applying a selection mask."
                                        } else if (active.paintedMask != null && ownsActiveDeck()) {
                                            notice = "This layer has an editable mask. Select Mask to paint it."
                                        } else if (active.compoundMask != null && ownsActiveDeck()) {
                                            notice = "Use Combine shapes to replace this linked mask, or remove it in Mask first."
                                        } else if (ownsActiveDeck() && selection != null && owner != null &&
                                            canAddPhotoMask(active) && ProToolMath.valid(selection) &&
                                            active.visible && active.opacity > 0f &&
                                            (active.kind == ProLayerKind.IMAGE || active.kind == ProLayerKind.ADJUSTMENT) &&
                                            ownsLayerEdit(owner)) {
                                            val updated = active.copy(mask = ProToolMath.applySelection(
                                                selection, active, document.canvasAspectRatio))
                                            if (updated == active || commit(withEditedLayer(owner, updated))) {
                                                draftSelection = null
                                                selectTool(ProSection.MASK)
                                                notice = "Layer mask applied. Your image remains editable."
                                            }
                                        }
                                    },
                                    onDiscard = { if (ownsActiveDeck()) draftSelection = null }
                                )
                                    }
                                }
                            }
                            ProSection.MASK -> if (active.compoundMask != null) {
                                Text("Linked selection mask", color = EditorWhite,
                                    modifier = Modifier.padding(horizontal = 12.dp))
                                ProMaskViewChoices(linkedMaskView, available && linkedMaskLayer === active) { view ->
                                    if (ownsLinkedMaskInspection(active)) linkedMaskView = view
                                }
                                if (active.kind == ProLayerKind.IMAGE) {
                                    TextButton(
                                        enabled = available && maskPreparation == null && active.visible && active.opacity > 0f,
                                        onClick = { beginEditableMask(active, active.compoundMask) },
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("pro-compound-mask-paint")
                                    ) { Text(if (maskPreparation == null) "Paint mask" else "Verifying source photo…") }
                                }
                                TextButton(enabled = available, onClick = {
                                    if (ownsDocumentDeck()) changeLayer { it.copy(compoundMask = null) }
                                }, modifier = Modifier.testTag("pro-compound-mask-remove")) { Text("Remove linked mask") }
                            } else if (composingMaskCorrectionReview != null) {
                                val review = composingMaskCorrectionReview
                                ProMaskCorrectionsPanel(active.name, review.mask.coverage.strokes, review.index,
                                    after = review.after, ready = review.draft?.let { layerEditFrame?.draft === it } == true,
                                    verifying = maskCorrectionApply?.review === review, enabled = available,
                                    issue = review.issue,
                                    onReview = { index, stroke -> chooseMaskCorrection(review, index, stroke) },
                                    onCompare = { compareMaskCorrection(review, it) },
                                    onRemove = { confirmMaskCorrection(review) },
                                    onReturnToList = { returnToMaskCorrections(review) },
                                    onClose = { if (maskCorrectionReview === review) closeMaskCorrectionReview() })
                            } else if (active.kind == ProLayerKind.IMAGE && active.mask == null) {
                                val placementMask = active.paintedMask
                                val placementOwner = if (placementMask == null) null else layerEditOwner(active)
                                val frozenPlacement = active.hasFrozenPaintedPerspective
                                val canPlace = placementOwner != null && !frozenPlacement &&
                                    ProPaintedMaskAttachment.supports(active, document.canvasAspectRatio)
                                val canFreeze = placementOwner != null &&
                                    placementMask?.canFreezePhotoPerspective(document, active) == true
                                ProEditableMaskPanel(
                                    layer = active, target = maskTarget, view = maskView, brush = maskBrush,
                                    enabled = available,
                                    creationUnavailable = when {
                                        maskPreparation != null -> "Verifying the source photo…"
                                        !active.visible || active.opacity <= 0f -> "Show the image layer to create a mask."
                                        else -> null
                                    },
                                    onTarget = { target ->
                                        if (ownsDocumentDeck()) {
                                            cancelGesture()
                                            maskTarget = target
                                            if (target == ProEditableMaskTarget.CONTENT) {
                                                maskView = ProEditableMaskView.COMPOSITE
                                            }
                                        }
                                    },
                                    onView = { view ->
                                        if (ownsDocumentDeck() && maskTarget == ProEditableMaskTarget.MASK) {
                                            maskView = view
                                        }
                                    },
                                    onBrush = { brush ->
                                        if (ownsDocumentDeck() && maskTarget == ProEditableMaskTarget.MASK) {
                                            if (maskStroke != null) finishMaskStroke(cancel = true)
                                            maskBrush = brush
                                        }
                                    },
                                    onCreate = { beginEditableMask(active) },
                                    onSetMaskEnabled = { enabled ->
                                        if (ownsDocumentDeck()) {
                                            cancelGesture()
                                            changeLayer { layer ->
                                                layer.copy(paintedMask = layer.paintedMask?.copy(enabled = enabled))
                                            }
                                        }
                                    },
                                    densityDraft = panelLayer?.paintedMask?.density,
                                    densityOwner = sliderControl,
                                    onDensity = if (placementOwner != null && placementMask?.enabled == true) {
                                        { value -> changePhotoMaskDensity(placementOwner, placementMask, value) }
                                    } else null,
                                    paintingUnavailable = if (!active.visible || active.opacity <= 0f) {
                                        "Show the image layer to paint its mask."
                                    } else null,
                                    onSetLinked = if (placementOwner != null && placementMask != null &&
                                        (canPlace || canFreeze || frozenPlacement)) {
                                        { linked -> changeMaskAttachment(placementOwner, placementMask, linked) }
                                    } else null,
                                    linkUnavailable = frozenMaskLinkNotice.takeIf {
                                        frozenPlacement && placementMask?.canRelinkFrozenPerspective(active) != true
                                    },
                                    onResetPlacement = if (placementOwner != null && placementMask != null &&
                                        placementMask.attachment != null && !frozenPlacement) {
                                        { changeMaskAttachment(placementOwner, placementMask, null) }
                                    } else null,
                                    onSetFixedPosition = if (canPlace && placementOwner != null &&
                                        placementMask != null && placementMask.attachment?.linked == false) {
                                        { x, y -> moveFixedMask(placementOwner, placementMask, x, y) }
                                    } else null,
                                    onEditCorrections = if (placementMask?.coverage?.strokes?.isNotEmpty() == true) {
                                        { openMaskCorrectionReview(active) }
                                    } else null,
                                    onRefineColorRange = if (placementMask?.colorRange?.size
                                            ?.let { ProColorRangeRefinement.supports(it) } == true) {
                                        { openColorRangeRefinement(active) }
                                    } else null
                                )
                            } else ProAnalyticMaskPanel(
                                layer = panelLayer ?: active,
                                enabled = available,
                                featherEnabled = ProLayerPrecision.canFeatherMask(document, active),
                                onOpenSelect = { if (ownsActiveDeck()) selectTool(ProSection.SELECT) },
                                onInvert = {
                                    if (ownsActiveDeck() && layerEditOwner(active) != null) {
                                        changeLayer { layer -> layer.copy(mask =
                                            layer.mask?.copy(inverted = !layer.mask.inverted)) }
                                        notice = "Mask inverted."
                                    }
                                },
                                onRemove = {
                                    if (ownsActiveDeck() && layerEditOwner(active) != null) {
                                        changeLayer { it.copy(mask = null) }
                                        notice = "Mask removed."
                                    }
                                },
                                onFeather = { value ->
                                    if (ownsActiveDeck() && ProLayerPrecision.canFeatherMask(latestDocument, active)) {
                                        changeLayer({ layer -> layer.copy(mask = layer.mask?.copy(feather = value)) }, true)
                                    }
                                },
                                onResetFeather = {
                                    if (ownsActiveDeck() && ProLayerPrecision.canFeatherMask(latestDocument, active)) {
                                        changeLayer { it.copy(mask = it.mask?.copy(feather = 0f)) }
                                    }
                                },
                                onFinish = { if (ownsActiveDeck()) finishSlider() }
                            )
                            ProSection.SUBJECT -> ProToolDeckContent {
                                val cutout = ProSubjectBackground.cutoutState(active)
                                val backdrop = cutout?.takeIf { it.layerId == subjectBackgroundLayerId }
                                    ?.let { ProSubjectBackground.target(document, it.layerId) }
                                val edgeEdit = visibleSubjectDefringe
                                val detail = visibleSubjectOpacity
                                if (backdrop != null && cutout != null) {
                                    val gradientOwner = remember(document, ownerId, saveTarget.workId,
                                        composedContentRevision, session.contentRevision, active.layerId) { Any() }
                                    val mounted = rememberProDialogMount(gradientOwner)
                                    ProSubjectBackgroundPanel(active.name, cutout.matteEnabled, backdrop, gradientOwner, available) {
                                        if (mounted.get()) onSubjectBackgroundAction(active, it)
                                    }
                                } else if (detail?.refining == true) {
                                    ProSubjectMatteRefinementPanel(
                                        active.name, detail.refinement, detail.after, ready = subjectPreviewReady,
                                        changed = detail.refinement != detail.owner.layer.paintedMask?.subject?.refinement,
                                        enabled = available && subjectTask == null,
                                        onRefinement = refineMatte@{ change ->
                                            val edit = subjectOpacityEdit
                                            if (edit == null || edit.token !== detail.token || !edit.refining ||
                                                subjectTask != null || !ownsDocumentDeck() || !ownsLayerEdit(edit.owner))
                                                return@refineMatte
                                            val current = edit.refinement
                                            val revised = when (change) {
                                                is ProSubjectMatteRefinementChange.Operation ->
                                                    ProSubjectMatteRefinement(change.value, current?.radiusPx ?: 1)
                                                is ProSubjectMatteRefinementChange.Radius ->
                                                    current?.takeIf { it.operation == change.operation }
                                                        ?.copy(radiusPx = change.value) ?: return@refineMatte
                                                ProSubjectMatteRefinementChange.Clear -> null
                                            }
                                            subjectOpacityEdit = edit.copy(refinement = revised, after = true)
                                        },
                                        onPreview = { onSubjectOpacityEvent(detail, ProSubjectOpacityEvent.Preview(it)) },
                                        onApply = { onSubjectOpacityEvent(detail, ProSubjectOpacityEvent.Apply) },
                                        onCancel = { onSubjectOpacityEvent(detail, ProSubjectOpacityEvent.Cancel) }
                                    )
                                } else if (detail != null) {
                                    ProSubjectOpacityPanel(active.name, detail.settings?.amount ?: 0, detail.after,
                                        ready = subjectPreviewReady,
                                        changed = detail.settings != detail.owner.layer.paintedMask?.subject?.opacity,
                                        enabled = available && subjectTask == null,
                                        onEvent = { onSubjectOpacityEvent(detail, it) })
                                } else if (edgeEdit != null) {
                                    ProSubjectDefringePanel(active.name, edgeEdit.settings, edgeEdit.after,
                                        ready = edgeEdit.after && subjectPreviewReady,
                                        changed = edgeEdit.settings != edgeEdit.owner.layer.paintedMask?.subject?.defringe,
                                        enabled = available && subjectTask == null,
                                        onEvent = { onSubjectDefringeEvent(edgeEdit, it) })
                                } else if (renderedRetexture != null) {
                                    ProRetexturePanel(active.name, renderedRetexture.material, renderedRetexture.radius,
                                        renderedRetexture.paints, renderedRetexture.before, renderedRetexture.changed,
                                        previewReady = readyRetexture != null,
                                        working = liquifyState.retextureApplying != null,
                                        editable = available && liquifyState.retextureGesture == null,
                                        areaAvailable = liquifyState.liquifyArea?.first === renderedRetexture.binding,
                                        warpAvailable = renderedRetexture.owner.layer.liquify?.strokes?.any {
                                            !it.mode.paintsProtection
                                        } == true,
                                        message = liquifyState.retextureMessage,
                                        onAction = { onRetextureAction(renderedRetexture, it) },
                                        onBrush = { paints, radius ->
                                            if (ownsDocumentDeck() && ownsRetexture(renderedRetexture) &&
                                                liquifyState.retextureGesture == null && liquifyState.retextureApplying == null) {
                                                liquifyState.retextureEdit = renderedRetexture.copy(paints = paints, radius = radius)
                                                liquifyState.retextureMessage = null
                                            }
                                        },
                                        onMaterial = { setting, value ->
                                            val latest = liquifyState.retextureEdit?.takeIf {
                                                it.owner === renderedRetexture.owner && !it.before && ownsRetexture(it)
                                            }
                                            if (latest != null && ownsDocumentDeck() && liquifyState.retextureGesture == null) {
                                                val material = when (setting) {
                                                    ProRetextureSetting.SCALE -> latest.material.copy(period = value)
                                                    ProRetextureSetting.RELIEF -> latest.material.copy(relief = value)
                                                    ProRetextureSetting.FOLLOW_WARP -> latest.material.copy(followsWarp = value != 0)
                                                }
                                                stageRetexture(latest, latest.copy(material = material))
                                            }
                                        })
                                } else if (liquifyState.showLiquify) {
                                    val review = liquifyState.liquifyStrokeReview
                                    val strengthEdit = shownLiquifyStrength
                                    if (strengthEdit != null) ProLiquifyStrengthPanel(
                                        strengthEdit.stroke, strengthEdit.strength, strengthEdit.after,
                                        ready = strengthEdit.draft?.let { layerEditDraft === it && layerEditFrame?.draft === it } == true,
                                        enabled = available && ownsLiquifyStrengthEdit(strengthEdit),
                                        checking = (liquifyState.liquifyApplying as? ProLiquifyApplication.Strength)?.edit === strengthEdit,
                                        message = liquifyState.liquifyMessage,
                                        onStrength = { adjustLiquifyStrength(strengthEdit, it) },
                                        onCompare = { compareLiquifyStrength(strengthEdit, it) },
                                        onApply = { applyLiquifyStrength(strengthEdit) },
                                        onCancel = {
                                            if (liquifyState.liquifyStrengthEdit === strengthEdit) closeLiquifyStrengthEdit()
                                        }
                                    ) else if (review != null) ProLiquifyStrokePanel(review, review.original,
                                        enabled = available && ownsLiquifyStrokeReview(review),
                                        checking = (liquifyState.liquifyApplying as? ProLiquifyApplication.Remove)?.review === review,
                                        message = liquifyState.liquifyMessage,
                                        onRemove = { removeLiquifyStroke(review, it) },
                                        onStrength = { openLiquifyStrength(review, it) },
                                        onBack = { if (liquifyState.liquifyStrokeReview === review) closeLiquifyStrokeReview() }
                                    ) else ProLiquifyPanel(
                                        layerName = active.name,
                                        brush = liquifyState.liquifyBrush,
                                        strokes = active.liquify?.strokes.orEmpty().size,
                                        enabled = available && currentLiquifyBinding(active) != null && liquifyState.liquifyStroke == null,
                                        preparing = liquifyState.liquifyOpening != null,
                                        applying = liquifyState.liquifyApplying != null,
                                        message = liquifyState.liquifyMessage,
                                        hasProtection = active.liquify?.hasProtection == true,
                                        showingProtection = liquifyState.showLiquifyProtection,
                                        onBrush = {
                                            if (ownsDocumentDeck() && liquifyState.showLiquify && liquifyState.liquifyStroke == null) {
                                                liquifyState.liquifyBrush = it
                                                liquifyState.liquifyMessage = null
                                            }
                                        },
                                        onShowProtection = {
                                            if (ownsDocumentDeck() && liquifyState.showLiquify && liquifyState.liquifyStroke == null) {
                                                liquifyState.showLiquifyProtection = it
                                            }
                                        },
                                        onClear = { clearLiquify(active) },
                                        onRetexture = { openRetexture(active) },
                                        onClose = { if (ownsDocumentDeck()) closeLiquify() },
                                        onEditStrokes = { openLiquifyStrokeReview(active) },
                                        hasArea = liquifyState.liquifyArea?.takeIf { it.first === currentLiquifyBinding(active) } != null,
                                        choosingArea = composingLiquifyAreaCapture != null,
                                        firstCorner = composingLiquifyAreaCapture?.first != null,
                                        onChooseArea = { chooseLiquifyArea(active) },
                                        onCancelArea = {
                                            if (composingLiquifyAreaCapture?.let(::ownsLiquifyArea) == true) {
                                                liquifyState.liquifyAreaCapture = null
                                                liquifyState.liquifyMessage = null
                                            }
                                        },
                                        onClearArea = {
                                            if (ownsDocumentDeck() && currentLiquifyBinding(active) != null) {
                                                liquifyState.liquifyArea = null
                                                liquifyState.liquifyMessage = null
                                            }
                                        }
                                    )
                                } else {
                                    if (cutout != null) {
                                        ProOpenSubjectBackground(available && subjectTask == null && subjectStroke == null) {
                                            openSubjectBackground(active)
                                        }
                                    }
                                    if (active.kind == ProLayerKind.IMAGE) {
                                        TextButton(enabled = available && active.visible && active.opacity > 0f,
                                            onClick = { openLiquify(active) },
                                            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-liquify-open")) {
                                            Text("Liquify")
                                        }
                                        TextButton(
                                            enabled = available && active.visible && active.opacity > 0f &&
                                                (visibleSubjectFrame != null || active.compoundMask != null),
                                            onClick = { openSubjectOutline(active) },
                                            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-subject-outline-open")
                                        ) { Text("Use outline path…") }
                                    }
                                    val frame = visibleSubjectFrame
                                    if (frame != null && active.paintedMask?.enabled == true &&
                                        active.paintedMask.subject?.atNativeResolution == true) {
                                        ProOpenSubjectDefringe(available && subjectPreviewReady && subjectTask == null &&
                                            subjectStroke == null) { openSubjectDefringe(frame) }
                                        ProOpenSubjectMatteRefinement(
                                            available && subjectPreviewReady && subjectTask == null && subjectStroke == null
                                        ) { openSubjectOpacity(frame, refining = true) }
                                        if (active.paintedMask.subject?.mask?.hasFractionalCoverage == true) {
                                            ProOpenSubjectOpacity(available && subjectPreviewReady && subjectTask == null &&
                                                subjectStroke == null) { openSubjectOpacity(frame) }
                                        }
                                    }
                                    val guides = subjectGuidance
                                    val result = subjectResult
                                    val progress = when {
                                        subjectTask != null -> ProSubjectProgress.RUNNING
                                        result != null && result.guidance == guides -> ProSubjectProgress.READY
                                        result != null -> ProSubjectProgress.OUTDATED
                                        else -> ProSubjectProgress.GUIDES
                                    }
                                    val controls = if (frame != null && guides != null) ProSubjectPanelState(
                                        layerId = frame.basis.layerId,
                                        hint = subjectHint,
                                        keepCount = guides.hints.count { it.kind == ProSubjectHintKind.KEEP },
                                        removeCount = guides.hints.count { it.kind == ProSubjectHintKind.REMOVE },
                                        progress = progress,
                                        preview = subjectView,
                                        canRun = subjectPreviewReady && guides.hints.any { it.kind == ProSubjectHintKind.KEEP } &&
                                            guides.hints.any { it.kind == ProSubjectHintKind.REMOVE },
                                        canApply = subjectPreviewReady && progress == ProSubjectProgress.READY &&
                                            result?.atNativeResolution == true,
                                        message = subjectMessage ?: if (progress == ProSubjectProgress.READY &&
                                            result?.atNativeResolution == false) {
                                            "This preview uses a smaller copy of the photo. Use Mask to edit the full-size source."
                                        } else null
                                    ) else null
                                    ProSubjectPanel(
                                        layer = active,
                                        state = controls,
                                        enabled = available && (subjectPreviewReady || frame != null && subjectMessage != null),
                                        unavailable = when {
                                            active.kind != ProLayerKind.IMAGE -> "Choose a photo layer."
                                            active.hasFrozenPaintedPerspective ->
                                                "Link the fixed mask before extracting this photo’s subject."
                                            active.hasPhotoPerspective -> "Reset photo perspective before extracting its subject."
                                            active.liquify != null -> "Clear this photo’s Liquify strokes before extracting its subject."
                                            active.paintedMask?.importedPixelMask != null ->
                                                "Use Mask to edit the imported PSD pixel mask."
                                            active.mask != null || active.compoundMask != null ||
                                                active.paintedMask?.linkedSelection != null ->
                                                "Remove the current selection mask before extracting the subject."
                                            !active.visible || active.opacity == 0f -> "Show this photo layer first."
                                            frame == null -> subjectMessage ?: "Verifying the photo for cutout…"
                                            !subjectPreviewReady && subjectMessage == null -> "Updating preview…"
                                            else -> null
                                        },
                                        onHint = { id, kind ->
                                            if (mayEditSubject(id) && subjectTask == null) {
                                                if (kind != subjectHint) subjectStroke = null
                                                subjectHint = kind
                                                subjectView = ProSubjectPreview.BEFORE
                                            }
                                        },
                                        onUndoGuide = { id ->
                                            if (ownsSubjectControls(id) && subjectTask == null &&
                                                guides != null && subjectGuidance === guides) {
                                                guides.hints.lastOrNull()?.let { last ->
                                                    guides.remove(last.id)?.let(::changeSubjectHints)
                                                }
                                            }
                                        },
                                        onClearGuides = { id ->
                                            if (ownsSubjectControls(id) && subjectTask == null && frame != null) {
                                                subjectResult = null
                                                changeSubjectHints(ProSubjectGuidance(frame.basis))
                                            }
                                        },
                                        onRun = ::runSubject,
                                        onCancel = { id ->
                                            if (frame?.basis?.layerId == id && frame === subjectFrame &&
                                                ownsLayerEdit(frame.owner)) cancelSubjectTask()
                                        },
                                        onPreview = { id, view ->
                                            if (mayEditSubject(id) && subjectTask == null && result?.guidance == guides) {
                                                subjectView = view
                                            }
                                        },
                                        onApply = ::applySubject
                                    )
                                }
                            }
                            ProSection.RETOUCH -> ProToolDeckContent {
                                val repairKind = authoredRepairKind
                                if (localTone.isOpen) {
                                    val toneOwner = localTone.binding ?: localTone.opening
                                    ProLocalTonePanel(active, localTone, available,
                                        ready = tonePresentation != null && layerEditFrame?.draft === toneLayerEdit,
                                        onBack = {
                                            if (ownsDocumentDeck() && (localTone.binding ?: localTone.opening) === toneOwner) {
                                                localTone.close()
                                            }
                                        },
                                        onApply = apply@{ draft ->
                                            if (!ownsDocumentDeck() || tonePresentation !== draft ||
                                                layerEditFrame?.draft !== toneLayerEdit) return@apply
                                            localTone.apply(context, scope, draft, ::ownsLocalTone, commit = { rendered ->
                                                val frame = layerEditFrame?.takeIf {
                                                    it.draft === latestToneLayerEdit && it.draft.layer === rendered.layer
                                                }
                                                frame != null && commit(withEditedLayer(rendered.owner, rendered.layer)).also { changed ->
                                                    if (changed) preview = frame.bitmap
                                                }
                                            }, accepted = {
                                                notice = if (draft.layer.localTone?.hasSpatialStroke == true ||
                                                    draft.owner.layer.localTone?.hasSpatialStroke == true) {
                                                    "Local adjustment applied."
                                                } else "Dodge & burn edit applied."
                                            })
                                        },
                                        onSelect = { id ->
                                            if (ownsDocumentDeck() && localTone.binding === toneOwner) {
                                                layerEditOwner(active)?.let { localTone.select(it, id, sourceRevision, ::ownsLocalTone) }
                                            }
                                        },
                                        onRevise = { id, strength ->
                                            if (ownsDocumentDeck() && localTone.binding === toneOwner) {
                                                layerEditOwner(active)?.let {
                                                    localTone.revise(it, id, strength, sourceRevision, ::ownsLocalTone)
                                                }
                                            }
                                        })
                                } else if (shownFillReview != null) {
                                    val review = shownFillReview
                                    val draft = review.draft
                                    val ready = draft != null && layerEditDraft === draft && layerEditFrame?.draft === draft
                                    ProFillReviewPanel(
                                        layerName = active.name,
                                        fills = review.original.recipe.operations.filter {
                                            it.kind == if (review.kind == ProAuthoredRepairKind.FILL)
                                                ProCloneOperationKind.HARMONIC_FILL else ProCloneOperationKind.DONOR
                                        },
                                        selected = review.operation,
                                        strength = review.strength,
                                        after = review.after,
                                        ready = ready,
                                        verifying = fillApplication?.review === review,
                                        enabled = available,
                                        onSelect = {
                                            if (review.kind == ProAuthoredRepairKind.FILL) previewFillRemoval(review, it)
                                            else selectRepairStrength(review, it)
                                        },
                                        onAdjustStrength = {
                                            review.operation?.let {
                                                if (review.kind == ProAuthoredRepairKind.FILL) previewFillStrength(review, it.stroke.strength)
                                                else selectRepairStrength(review, it)
                                            }
                                        },
                                        onStrength = { previewFillStrength(review, it) },
                                        onCompare = { compareFillPreview(review, it) },
                                        onApply = {
                                            if (ownsDocumentDeck() && ownsFillReview(review) && review.after && ready &&
                                                fillApplication == null && layerEditDraft === draft && layerEditFrame?.draft === draft) {
                                                fillApplication = ProFillApplication(review)
                                            }
                                        },
                                        onCancelSelection = { if (ownsFillReview(review)) clearFillSelection() },
                                        onClose = { if (ownsFillReview(review)) closeFillReview() },
                                        kind = review.kind,
                                        hardness = review.hardness,
                                        onAdjustHardness = if (review.kind == ProAuthoredRepairKind.FILL) null else {
                                            { review.operation?.let { selectRepairHardness(review, it) } }
                                        },
                                        onHardness = if (review.kind == ProAuthoredRepairKind.FILL) null else {
                                            { previewRepairHardness(review, it) }
                                        }
                                    )
                                } else if (shownCloneDonorReview != null) {
                                    val review = shownCloneDonorReview
                                    val staged = if (review.replacement != null) review.replacement else review.raw
                                    ProCloneDonorReviewPanel(active.name, review.original.recipe.operations, review.operation,
                                        comparing = review.replacement != null, after = review.after,
                                        ready = staged != null && layerEditDraft === staged && layerEditFrame?.draft === staged,
                                        working = cloneDonorReviewWork?.review === review, enabled = available, issue = review.issue,
                                        canChoose = { canReviewDonor(active, document, it, review.kind) },
                                        onChoose = { showCloneDonorSample(review, it) },
                                        onCompare = { compareCloneDonor(review, it) },
                                        onPickAgain = { review.operation?.let { showCloneDonorSample(review, it) } },
                                        onApply = {
                                            val draft = review.replacement
                                            if (ownsDocumentDeck() && ownsCloneDonorReview(review) && review.after && draft != null &&
                                                cloneDonorReviewWork == null && layerEditDraft === draft && layerEditFrame?.draft === draft) {
                                                cloneDonorReviewWork = ProCloneDonorReviewWork.Apply(review)
                                            }
                                        },
                                        onBack = { returnFromCloneDonor(review) },
                                        kind = review.kind,
                                        onRefresh = if (review.kind == ProAuthoredRepairKind.HEAL) {
                                            { review.operation?.let { captureHealDonor(review, it.stroke.donor) } }
                                        } else if (review.kind == ProAuthoredRepairKind.CLONE &&
                                            review.operation?.sampling?.let { it != ProCloneSampling.ORIGINAL } == true) {
                                            { refreshCloneDonor(review) }
                                        } else null)
                                } else if (repairKind != null && ProAuthoredClone.basisFor(active) != null) {
                                    val healing = repairKind == ProAuthoredRepairKind.HEAL
                                    val record = if (healing) active.authoredHeal else active.authoredClone
                                    val maximumRadius = if (repairKind.usesSmallPatch) {
                                        ProHarmonicFill.maxBrushRadius(requireNotNull(active.sourceSize))
                                    } else ProAuthoredClone.MAX_RADIUS
                                    ProAuthoredClonePanel(
                                        layerName = active.name,
                                        strokeCount = record?.recipe?.operations?.count {
                                            it.kind == when (repairKind) {
                                                ProAuthoredRepairKind.FILL -> ProCloneOperationKind.HARMONIC_FILL
                                                ProAuthoredRepairKind.BLEND -> ProCloneOperationKind.SEAMLESS_BLEND
                                                else -> ProCloneOperationKind.DONOR
                                            }
                                        } ?: 0,
                                        brush = cloneBrush.copy(radius = cloneBrush.radius.coerceAtMost(maximumRadius)),
                                        donorChosen = currentCloneDonor(active) != null,
                                        checkingDonor = cloneDonorRequest != null,
                                        enabled = available && cloneGesture == null && canEditLayer(selected),
                                        capturing = cloneCapture != null,
                                        kind = repairKind,
                                        maximumRadius = maximumRadius,
                                        onBrush = { if (ownsDocumentDeck() && cloneGesture == null) cloneBrush = it },
                                        onClearDonor = {
                                            if (ownsDocumentDeck() && cloneGesture == null && cloneCapture == null) {
                                                cloneDonor = null
                                                cloneAlignment = null
                                            }
                                        },
                                        onBack = { if (ownsDocumentDeck()) clearCloneTool() },
                                        onCancelCapture = cloneCapture?.let { capture -> { cancelRepairCapture(capture) } },
                                        donorMode = cloneDonorMode,
                                        sampling = cloneSampling,
                                        availableSampling = ProCloneSampling.entries.filter { scope ->
                                            scope == ProCloneSampling.ORIGINAL || (repairKind.samplesStack &&
                                                ProCloneStackSample.prepare(document, active, scope, healing) != null)
                                        },
                                        onSampling = { next ->
                                            if (ownsDocumentDeck() && cloneGesture == null && cloneCapture == null &&
                                                authoredRepairKind == repairKind && repairKind.samplesStack && cloneSampling != next &&
                                                (next == ProCloneSampling.ORIGINAL ||
                                                    ProCloneStackSample.prepare(latestDocument, active, next, healing) != null)) {
                                                cloneSampling = next
                                                cloneDonorRequest = null
                                                cloneDonor = null
                                                cloneAlignment = null
                                            }
                                        },
                                        alignmentSet = currentCloneAlignment(currentCloneDonor(active)) != null,
                                        onDonorMode = { mode ->
                                            if (ownsDocumentDeck() && cloneGesture == null && cloneCapture == null &&
                                                authoredRepairKind == ProAuthoredRepairKind.CLONE && cloneDonorMode != mode) {
                                                cloneDonorMode = mode
                                                cloneAlignment = null
                                            }
                                        },
                                        onEditDonors = if (repairKind.samplesStack &&
                                            canEditCapturedDonors(active, document, repairKind)) {
                                            { openCloneDonorReview(active) }
                                        } else null,
                                        onEditFills = if (repairKind == ProAuthoredRepairKind.FILL &&
                                            record?.recipe?.operations?.any { it.kind == ProCloneOperationKind.HARMONIC_FILL } == true) {
                                            { openFillReview(active) }
                                        } else null,
                                        onEditStrength = if (repairKind in setOf(ProAuthoredRepairKind.CLONE,
                                                ProAuthoredRepairKind.HEAL, ProAuthoredRepairKind.PATCH) &&
                                            record?.recipe?.operations?.any { it.kind == ProCloneOperationKind.DONOR } == true) {
                                            { openFillReview(active, repairKind) }
                                        } else null
                                    )
                                } else {
                                    if (ProLocalToneRecord.supports(active)) {
                                        ProOpenLocalTone(
                                            enabled = available && active.visible && active.opacity > 0f && canEditLayer(selected),
                                            canUseLocalDetail = active.sourceSize?.let { ProLocalToneRecord.supportsNativeGrid(it) } == true
                                        ) {
                                            if (ownsDocumentDeck()) {
                                                layerEditOwner(active)?.let {
                                                    retouchSource = null
                                                    retouchSourceImage = null
                                                    localTone.open(context, scope, it, sourceRevision, ::ownsLocalTone)
                                                }
                                            }
                                        }
                                    }
                                    if (ProAuthoredClone.basisFor(active) != null) {
                                        FlowRow(Modifier.fillMaxWidth()) {
                                            ProAuthoredRepairKind.entries.filter {
                                                it != ProAuthoredRepairKind.BLEND || ProSeamlessBlend.supports(active)
                                            }.forEach { kind ->
                                                TextButton(
                                                    enabled = available && canEditLayer(selected) &&
                                                        active.visible && active.opacity > 0f,
                                                    onClick = {
                                                        if (ownsDocumentDeck() && layerEditOwner(active) != null) {
                                                            retouchSource = null
                                                            retouchSourceImage = null
                                                            authoredRepairKind = kind
                                                            notice = ""
                                                        }
                                                    },
                                                    modifier = Modifier.heightIn(min = 48.dp).testTag(
                                                        when (kind) {
                                                            ProAuthoredRepairKind.CLONE -> "pro-continuous-clone"
                                                            ProAuthoredRepairKind.HEAL -> "pro-sampled-heal"
                                                            ProAuthoredRepairKind.PATCH -> "pro-matched-patch"
                                                            ProAuthoredRepairKind.FILL -> "pro-fill-from-edges"
                                                            ProAuthoredRepairKind.BLEND -> "pro-seamless-blend"
                                                        }
                                                    )
                                                ) { Text(kind.title) }
                                            }
                                        }
                                    }
                                    ProRetouchPanel(
                                        layer = active,
                                        mode = retouchKind,
                                        onMode = {
                                            retouchKind = it
                                            retouchSource = null
                                            retouchSourceImage = null
                                        },
                                        radius = retouchRadius,
                                        onRadius = { retouchRadius = it },
                                        strength = retouchStrength,
                                        onStrength = { retouchStrength = it },
                                        sourceChosen = retouchSource != null,
                                        onClearSource = { retouchSource = null; retouchSourceImage = null },
                                        onUndoMark = {
                                            changeLayer { it.copy(retouches = it.retouches.dropLast(1)) }
                                        },
                                        onClearMarks = {
                                            changeLayer { it.copy(retouches = emptyList()) }
                                        }
                                    )
                                }
                            }
                            ProSection.PIXEL -> ProToolDeckContent {
                                val supportsStack = active.kind == ProLayerKind.IMAGE ||
                                    active.kind == ProLayerKind.ADJUSTMENT
                                if (supportsStack) {
                                    TextButton(
                                        enabled = available, onClick = {
                                            if (ownsDocumentDeck()) {
                                                cancelDeckSlider()
                                                showOrderedEffects = !showOrderedEffects
                                                closeEffectMask()
                                                orderedEffectsEpoch++
                                                selectedOrderedEffect = null
                                            }
                                        }, modifier = Modifier.testTag("pro-ordered-effects-open")
                                    ) {
                                        Text(if (showOrderedEffects) "Basic effects" else "Effect stack")
                                    }
                                }
                                if (!showOrderedEffects || !supportsStack) {
                                    ProPixelEffectPanel(
                                        layer = panelLayer ?: active,
                                        canAdd = document.layers.size < ProMath.MAX_LAYERS,
                                        enabled = available,
                                        onAdd = ::openLayerCreation,
                                        onEffect = { effect -> changeLayer { it.copy(effect = effect) } },
                                        onAmount = { amount -> changeLayer({ it.copy(effectAmount = amount) }, true) },
                                        onAmountDone = ::finishSlider
                                    )
                                } else if (visibleBevelOwner != null) {
                                    val edit = insetBevelDraft?.takeIf { it.owner === visibleBevelOwner }
                                    val draft = layerEditDraft?.takeIf { it.owner === edit?.owner }
                                    val effect = draft?.layer?.effectStack?.effects?.singleOrNull { it.id == edit?.effectId }
                                    ProInsetBevelDraftPanel(active.name, effect,
                                        ready = draft != null && layerEditFrame?.draft === draft,
                                        working = insetBevelApply != null, error = insetBevelError,
                                        displacementAxis = insetBevelOpening?.displacementAxis ?: effect?.displacement?.axis,
                                        onWidth = { amount -> edit?.let { tuneInsetBevel(it) { item -> item.copy(amount = amount) } } },
                                        onStrength = { amount -> edit?.let { tuneInsetBevel(it) { item -> item.copy(strength = amount) } } },
                                        onApply = { edit?.let(::applyInsetBevel) },
                                        onCancel = {
                                            if (ownsDocumentDeck() && ownsInsetBevel(visibleBevelOwner) &&
                                                (insetBevelOpening?.owner === visibleBevelOwner ||
                                                    insetBevelDraft?.owner === visibleBevelOwner)) closeInsetBevel()
                                        })
                                } else {
                                    val maskEditor = effectMaskEditor?.takeIf { ownsEffectMaskEditor(it, active) }
                                    if (maskEditor != null) {
                                        val effect = requireNotNull(selectedEffectOn(active))
                                        val mask = requireNotNull(effect.paintedMask)
                                        ProEffectMaskRangeActions(
                                            effect = effect,
                                            enabled = available && effectMaskStroke == null && effectMaskRangeCopy == null,
                                            onRefine = { openEffectMaskRangeRefinement(maskEditor, active, effect) },
                                            onPosition = { openEffectMaskBasePosition(maskEditor, active, effect) }
                                        )
                                        ProEffectMaskPanel(
                                            effectName = effect.label, layerName = active.name,
                                            brush = effectMaskBrush, view = effectMaskView,
                                            inspectionReady = effectMaskInspection != null,
                                            enabled = available && effectMaskStroke == null,
                                            maskEnabled = mask.enabled,
                                            hasRefinedRange = mask.refinedRange != null,
                                            canCopyRange = effectMaskRangeToCopy(active, effect) != null,
                                            copyingRange = effectMaskRangeCopy?.editor === maskEditor,
                                            onCopyRange = { copyEffectMaskRange(maskEditor, active) },
                                            onView = {
                                                if (effectMaskStroke == null && ownsEffectMaskDeck(maskEditor, active)) {
                                                    effectMaskView = it
                                                }
                                            },
                                            onBrush = {
                                                if (ownsEffectMaskDeck(maskEditor, active)) effectMaskBrush = it
                                            },
                                            onClose = {
                                                if (ownsEffectMaskDeck(maskEditor, active)) closeEffectMask()
                                            },
                                            onSetMaskEnabled = { setEffectMaskEnabled(maskEditor, active, it) },
                                            onRemove = { removeEffectMask(maskEditor, active) }
                                        )
                                    } else {
                                        TextButton(
                                            enabled = available && active.layerId != null,
                                            onClick = { active.layerId?.let { openEffectActions(setOf(it)) } },
                                            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-actions-open")
                                        ) { Text("Saved actions") }
                                        val identified = remember(active, selected, saveTarget.workId) {
                                            if (active.layerId == null) active.withNewLayerId() else active
                                        }
                                        val target = identified.effectOwner()?.let {
                                            ProOrderedEffectsTarget(ownerId, saveTarget.workId, it, contentRevision, sourceRevision)
                                        }
                                        val stack = (panelLayer?.takeIf { it.layerId == active.layerId } ?: active).effectStack
                                        val selection = selectedOrderedEffect?.takeIf { id ->
                                            stack?.effects?.any { it.id == id } == true
                                        } ?: stack?.effects?.firstOrNull()?.id

                                        fun ownsEffectLayer(request: ProOrderedEffectsTarget): Boolean =
                                            target == request && section == ProSection.PIXEL && showOrderedEffects &&
                                                composedOrderedEffectsEpoch == orderedEffectsEpoch && ownsDocumentDeck() && latestDocument.layers.getOrNull(selected) === active
                                        fun ownsEffect(request: ProOrderedEffectTarget): Boolean =
                                            ownsEffectLayer(request.layer) && active.effectStack?.effects?.any {
                                                it.id == request.effectId
                                            } == true

                                        fun ownsSelectedEffect(request: ProOrderedEffectTarget): Boolean {
                                            if (!ownsEffect(request)) return false
                                            val effects = active.effectStack?.effects.orEmpty()
                                            val current = selectedOrderedEffect?.takeIf { id -> effects.any { it.id == id } }
                                                ?: effects.firstOrNull()?.id
                                            return current == request.effectId
                                        }

                                        fun updateEffect(
                                            request: ProOrderedEffectTarget,
                                            setting: ProOrderedEffectSetting? = null,
                                            edit: (ProEffectInstance) -> ProEffectInstance
                                        ) {
                                            if (!ownsSelectedEffect(request)) return
                                            val slider = setting?.let { request to it }
                                            if (slider != pendingEffectSlider) cancelDeckSlider()
                                            pendingEffectSlider = slider
                                            changeLayer({ layer ->
                                                val previous = layer.effectStack
                                                val effect = previous?.effects?.singleOrNull { it.id == request.effectId }
                                                if (effect == null) layer
                                                else layer.copy(effectStack = previous?.replace(edit(effect)) ?: previous)
                                            }, sliding = slider != null)
                                        }

                                        val maskTarget = target?.let { layer ->
                                            selection?.let { id -> ProOrderedEffectTarget(layer, id) }
                                        }
                                        if (active.kind == ProLayerKind.IMAGE && active.sourceSize != null &&
                                            active.nativePlacementId != null && maskTarget != null) {
                                            val hasMask = active.effectStack?.effects?.firstOrNull {
                                                it.id == maskTarget.effectId
                                            }?.paintedMask != null
                                            TextButton(
                                                enabled = available && effectMaskRequest == null &&
                                                    active.visible && active.opacity > 0f,
                                                onClick = {
                                                    if (ownsSelectedEffect(maskTarget)) {
                                                        cancelDeckSlider()
                                                        openEffectMask(active, maskTarget.effectId)
                                                    }
                                                },
                                                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-effect-mask-open")
                                            ) { Text(if (hasMask) "Edit effect mask" else "Add effect mask") }
                                        }
                                        ProOrderedEffectsPanel(
                                            target = target,
                                            layerName = active.name,
                                            stack = stack,
                                            selectedId = selection,
                                            enabled = available,
                                            canAdd = document.effectInstanceCount() <
                                                ProMath.MAX_EFFECT_INSTANCES &&
                                                (active.effectStack?.effects?.size ?: 0) < ProEffectStack.MAX_EFFECTS,
                                            unavailable = if (target == null) "This layer is unavailable for effects." else null,
                                            onAddInsetBevel = if (ProInsetBevel.supports(active) && active.visible && active.opacity > 0f) {
                                                { request -> if (ownsEffectLayer(request)) openSpatialEffect(active) }
                                            } else null,
                                            onAddDisplacement = if (ProInsetBevel.supports(active) && active.visible &&
                                                active.opacity > 0f && active.displacementSource() == null) {
                                                { request, axis -> if (ownsEffectLayer(request)) openSpatialEffect(active, axis) }
                                            } else null,
                                            onAdd = { request, kind ->
                                                if (ownsEffectLayer(request)) {
                                                    cancelDeckSlider()
                                                    if (document.effectInstanceCount() <
                                                        ProMath.MAX_EFFECT_INSTANCES) {
                                                        val effect = ProEffectInstance(java.util.UUID.randomUUID().toString(), kind)
                                                        val next = (identified.effectStack ?: ProEffectStack(request.owner)).append(effect)
                                                        val owner = layerEditOwner(active)
                                                        if (next != null && owner != null &&
                                                            commit(withEditedLayer(owner, identified.copy(effectStack = next)))) {
                                                            selectedOrderedEffect = effect.id
                                                        }
                                                    }
                                                }
                                            },
                                            onSelect = { request ->
                                                if (ownsEffect(request)) {
                                                    cancelDeckSlider()
                                                    selectedOrderedEffect = request.effectId
                                                }
                                            },
                                            onEnabled = { request, enabled ->
                                                updateEffect(request) { it.copy(enabled = enabled) }
                                            },
                                            onBrightnessRange = { request, range ->
                                                if (ownsSelectedEffect(request)) {
                                                    updateEffect(request) { effect ->
                                                        if (!effect.acceptsBrightnessRange) effect
                                                        else effect.copy(brightnessRange = range)
                                                    }
                                                }
                                            },
                                            onStrength = { request, value ->
                                                updateEffect(request, ProOrderedEffectSetting.STRENGTH) { it.copy(strength = value) }
                                            },
                                            onAmount = { request, value ->
                                                updateEffect(request, ProOrderedEffectSetting.AMOUNT) { it.copy(amount = value) }
                                            },
                                            onValueFinished = { request, setting ->
                                                if (ownsSelectedEffect(request) &&
                                                    pendingEffectSlider == (request to setting)) {
                                                    pendingEffectSlider = null
                                                    finishSlider()
                                                }
                                            },
                                            onMoveBefore = { request, peer ->
                                                if (ownsSelectedEffect(request)) {
                                                    cancelDeckSlider()
                                                    changeLayer { layer ->
                                                        val next = layer.effectStack?.moveBefore(request.effectId, peer)
                                                        if (next == null) layer else layer.copy(effectStack = next)
                                                    }
                                                }
                                            },
                                            onRemove = { request ->
                                                if (ownsSelectedEffect(request)) {
                                                    cancelDeckSlider()
                                                    changeLayer { layer ->
                                                        val next = layer.effectStack?.remove(request.effectId)
                                                        layer.copy(effectStack = next?.takeIf { it.effects.isNotEmpty() })
                                                    }
                                                    selectedOrderedEffect = null
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                            ProSection.GRADE -> ProGradePanel(
                                layer = panelLayer ?: active,
                                enabled = available,
                                canAdd = document.layers.size < ProMath.MAX_LAYERS,
                                onOpenAddLayer = ::openLayerCreation,
                                onLeaveControl = {
                                    if (!ownsActiveDeck() || !canEditDocument()) false else {
                                        cancelGesture()
                                        true
                                    }
                                },
                                onGrade = { grade ->
                                    if (latestDocument.layers.getOrNull(selected) === active) {
                                        changeLayer({ it.copy(edits = it.edits.copy(grade = grade)) }, true)
                                    }
                                },
                                onCommitGrade = { grade ->
                                    if (section == ProSection.GRADE && sliderControl === latestSliderControl &&
                                        latestDocument.layers.getOrNull(selected) === active) {
                                        changeLayer { it.copy(edits = it.edits.copy(grade = grade)) }
                                    }
                                },
                                onFinish = ::finishSlider
                            )
                            ProSection.LAYERS, ProSection.BLEND, ProSection.CANVAS -> Unit
                            }
                        }
                    }
                }
            }
        },
        strip = {
            if (chrome && hasWork && expanded) {
                ProToolStrip(section, ::selectTool, available, toolStripState)
            }
        },
        footer = {
            if (chrome) {
                WorkspaceToolsBar(
                    expanded = expanded && hasWork,
                    onOpenTools = { expanded = true },
                    onToggleExpanded = {
                        if (expanded) cancelDeckSlider()
                        expanded = !expanded
                    },
                    target = if (hasWork) listOfNotNull(
                        section.title, activeGroup?.name ?: active?.name,
                        if (activeGroup != null) "Layer group" else active?.kind?.label
                    ).joinToString(" · ") else "No Pro work loaded",
                    enabled = available && hasWork
                )
            }
        }
    )

    ProWorkspaceDialogs {
        colorRangeNameEdit?.let { target ->
            SaveNameDialog("Save Color range", "Keep this sampled recipe in the editable project.", target.name,
                onName = {
                    if (colorRangeNameEdit === target && target.pending == null) {
                        colorRangeNameEdit = target.copy(name = it, error = null)
                    }
                },
                onSave = { requestColorRangeSave(target) },
                onDismiss = { if (colorRangeNameEdit === target) colorRangeNameEdit = null },
                error = if (target.pending != null) "Checking the original photo…" else target.error
            )
        }
        channelEdit?.let { target ->
            SaveNameDialog(
                if (target.channelId == null) "Save selection" else "Rename selection",
                if (target.channelId == null)
                    "Save this selection in the editable project and clear the active selection. Use Recall to select it again."
                else "Keep this selection in the editable project.", target.name,
                onName = { channelEdit = target.copy(name = it, error = null) },
                onSave = { finishChannelEdit(target) },
                onDismiss = { channelEdit = null },
                error = target.error
            )
        }
        groupOffset?.let { target ->
            ProGroupTransformDialog(target, onApply = { x, y, scale, angle ->
                if (groupOffset !== target || !ownsGroupEdit(target) || grouping != null ||
                    section != ProSection.LAYERS || groupOpacityEdit != null) {
                    "The selected group changed. Close this dialog and select it again."
                } else when (val result = ProLayerArrangement.transformGroup(target.original, target.id, x, y, scale, angle,
                    exportSize = ProMath.intendedCanvasSize(target.original).within(ProMath.MAX_EXPORT_EDGE, exportPixelBudget))) {
                    is ProArrangementResult.Applied -> {
                        if (commit(result.document)) {
                            groupOffset = null
                            finishedOutput = false
                            null
                        } else "This project cannot store the group transform."
                    }
                    is ProArrangementResult.Declined -> result.message
                    ProArrangementResult.Unchanged -> null
                }
            }, onDismiss = { if (groupOffset === target) groupOffset = null })
        }
        renameGroup?.let { (target, name) ->
            SaveNameDialog("Rename group", "Choose a name for this group.", name,
                onName = { renameGroup = target to it }, onSave = {
                    val trimmed = name.trim()
                    if (trimmed.isNotEmpty()) applyGroupEdit(target) { it.renameGroup(target.id, trimmed) }
                    renameGroup = null
                }, onDismiss = { renameGroup = null })
        }
        rename?.let { (target, name) ->
            SaveNameDialog("Rename layer", "Choose a name for this layer.", name,
                onName = { rename = target to it }, onSave = {
                    val trimmed = name.trim()
                    if (trimmed.isNotEmpty() && trimmed != target.layer.name && ownsLayerEdit(target)) {
                        commit(withEditedLayer(target, target.layer.copy(name = trimmed)))
                    }
                    rename = null
                }, onDismiss = { rename = null })
        }
        subjectOutline?.let { request ->
            ProSubjectOutlineDialog(
                targetName = request.owner.layer.name,
                guides = remember(request.owner.document) { ProSubjectOutline.guides(request.owner.document) },
                selectedId = request.guideId,
                hideGuide = request.hideGuide,
                replacing = request.owner.layer.compoundMask != null,
                result = subjectOutlineResult?.takeIf { it.first === request }?.second,
                onSelect = { id ->
                    if (ownsSubjectOutline(request) && id != request.guideId) {
                        subjectOutlineResult = null
                        subjectOutline = request.copy(guideId = id)
                    }
                },
                onHideGuide = { value ->
                    if (ownsSubjectOutline(request) && value != request.hideGuide) {
                        subjectOutlineResult = null
                        subjectOutline = request.copy(hideGuide = value)
                    }
                },
                onApply = { applySubjectOutline(request) },
                onDismiss = {
                    subjectOutline = null
                    subjectOutlineResult = null
                }
            )
        }
        effectActionState?.let { state ->
            ProEffectActionDialog(state.dialog) { event -> onEffectActionEvent(event, state.owner) }
        }
        linkedOriginalsRequest?.let { link ->
            fun ownsLink(): Boolean = linkedOriginalsRequest === link &&
                pendingDeparture?.token == link.departure.token && owns(link.departure.token) &&
                latestDocument === link.departure.document && latestSession.ownerId == ownerId &&
                latestSession.contentRevision <= contentRevision && departureStage == ProDepartureStage.LOADING
            LaunchedEffect(link, document, contentRevision, sourceRevision, saveTarget.workId, session.ownerId) {
                if (linkedOriginalsRequest === link && !ownsLink()) {
                    cancelDeparture()
                    notice = "The work changed. Choose the linked project or original again."
                }
            }
            key(link.departure.token.operationId) {
                ProLinkedOriginalsDialog(link.plan, context, link.relinking, ::ownsLink, onOpened = { ready ->
                    if (!ownsLink()) false else {
                        val project = ready.project
                        val target = ready.selectedLayerId?.let(project.document::indexOfLayerId)?.takeIf { it >= 0 }
                        val adopted = finishDeparture(link.departure, project.document, project.resetDocument,
                            replacementOnly = link.relinking, preparedSelection = target)
                        if (!adopted && departureStage == ProDepartureStage.PROMPT) linkedOriginalsRequest = null
                        adopted
                    }
                }, onCancel = {
                    if (ownsLink()) {
                        cancelDeparture()
                        notice = "Linked originals canceled. Current work kept."
                    }
                })
            }
        }
        layeredExportReview?.let { review ->
            ProOraReviewDialog(
                title = when (review.format) {
                    ProLayeredFormat.EMBEDDED_PRO -> "Export Pro project package"
                    ProLayeredFormat.LINKED_PRO -> "Export linked Pro project"
                    else -> "Export ${review.format.label}"
                },
                warning = when (review.format) {
                    ProLayeredFormat.EMBEDDED_PRO -> "Includes the editable project, Reset state and original assets."
                    ProLayeredFormat.LINKED_PRO -> "Includes editable layers and Reset state. To open it, choose matching originals."
                    else -> "This ${review.format.outputNoun} keeps separate raster layers. Native editable records stay in your Pro project."
                },
                notes = review.notes,
                confirmLabel = "Choose destination…",
                onConfirm = { confirmLayeredExport(review) },
                onDismiss = { if (!busy) closeLayeredExportReview() },
                failure = layeredReviewFailure,
                busy = busy,
                format = review.format
            )
        }
        layeredImportReview?.let { review ->
            val pending = review as? ProLayeredImportReview.Pending
            ProOraReviewDialog(
                title = if (pending != null) "Review ${review.format.label} import" else "${review.format.label} import details",
                warning = if (pending != null) {
                    "Some records stay only in the original file. Review what will carry over before opening it as layers."
                } else "The opened layers are ready. The selected ${review.format.outputNoun} stays unchanged.",
                notes = review.notes,
                confirmLabel = if (pending != null) "Open as layers" else "Done",
                onConfirm = { if (pending != null) confirmLayeredImport(pending) else closeLayeredImportReview() },
                onDismiss = ::closeLayeredImportReview,
                cancelLabel = if (pending != null) "Cancel" else null,
                format = review.format
            )
        }
        ProRasterExportDialogs(
            state = projectDialogs,
            document = document,
            linkedOutputSize = exportOutputSize,
            safeExportSize = safeExportSize,
            intendedExportSize = intendedExportSize,
            onRecover = ::resolveExportRecovery,
            onDismissRecovery = { showExportRecovery = false },
            onSettings = { exportSettings = it },
            onSave = ::startExport,
            onDismissExport = { showExport = false }
        )
        canvasSizeEdit?.let { edit ->
            val blank = ProMath.sizedBlankCanvas(edit.document)
            ProCanvasSizeDialog(
                size = requireNotNull(edit.document.canvasSize),
                detail = when {
                    edit.resample -> "Resample photos for export and keep the composition’s proportions and editable layers."
                    blank -> null
                    edit.document.layers.any { it.cubicPath != null } ->
                        "Keeps each layer’s position and size. The canvas grows or trims at the right and bottom edges."
                    else -> "Keeps each photo’s position and size. The canvas grows or trims at the right and bottom edges."
                },
                resample = edit.resample,
                onDismiss = { if (canvasSizeEdit === edit) canvasSizeEdit = null },
                onApply = applySize@{ size ->
                    if (canvasSizeEdit !== edit || section != ProSection.CANVAS || latestDocument !== edit.document ||
                        edit.workId != saveTarget.workId || edit.revision != contentRevision || !canEditDocument()) {
                        return@applySize if (edit.resample) "The project changed. Reopen Image size to try again."
                        else "The canvas changed. Reopen Canvas size to try again."
                    }
                    if (blank) {
                        canvasSizeEdit = null
                        if (size != edit.document.canvasSize) {
                            val updated = edit.document.copy(canvasSize = size, sourceAspectRatio = null)
                            commit(updated.copy(sourceCanvasSetup = ProCanvasSetup.from(updated)))
                        }
                        return@applySize null
                    }
                    val change = if (edit.resample) ProImageSize.resize(edit.document, size, exportPixelBudget)
                        else ProCanvasExtent.resize(edit.document, size, exportPixelBudget)
                    when (change) {
                        is ProCanvasExtentChange.Declined -> change.reason
                        ProCanvasExtentChange.Unchanged -> {
                            canvasSizeEdit = null
                            null
                        }
                        is ProCanvasExtentChange.Changed -> {
                            if (!commit(change.document)) {
                                return@applySize if (edit.resample) "Could not change the image size."
                                else "Could not change the canvas size."
                            }
                            canvasSizeEdit = null
                            null
                        }
                    }
                }
            )
        }
        pendingDeparture?.takeIf { departureStage == ProDepartureStage.PROMPT }?.let { request ->
            val emptySetup = request.document.layers.isEmpty() && !ProMath.valid(request.document)
            WorkspaceDepartureDialog(
                title = if (emptySetup) "Unsaved canvas setup" else "Unsaved Pro changes",
                message = if (emptySetup)
                    "This canvas setup has changed. Add a layer before saving it, or discard the setup to continue."
                    else "Save the current Pro changes before leaving? Discard restores the saved or entry version.",
                saveEnabled = !emptySetup && ProMath.valid(request.document),
                saveDisabledReason = if (emptySetup) "Add a layer before saving this setup." else null,
                onSave = { startSave() },
                onDiscard = {
                    if (ownsCapture(request.token, request.document, request.session)) {
                        pendingDeparture = request.copy(discard = true)
                        departureStage = ProDepartureStage.READY
                    } else cancelDeparture()
                },
                onCancel = ::cancelDeparture,
                discardLabel = if (emptySetup) "Discard setup" else "Discard"
            )
        }
        ProSavedProjectDialogs(
            state = projectDialogs,
            workingDrafts = workingDrafts,
            onName = ::changeSaveName,
            onSave = ::submitSaveName,
            onSaveRejectedAsCopy = ::saveRejectedAsCopy,
            onReplace = ::saveProject,
            onCancelSave = ::cancelSave,
            onNamedOpen = ::openProject,
            onDraftOpen = ::openWorkingDraft,
            onPrepareDelete = ::prepareSavedProjectDelete,
            onDismissShelf = { if (!busy) showProjects = false },
            onCloseShelf = { showProjects = false },
            onConfirmDelete = ::confirmSavedProjectDelete,
            onDismissDelete = { if (!busy) pendingSavedDelete = null }
        )
        if (confirmDelete) WorkspaceDeleteDialog(
            message = "Delete this Pro composition and its working history?",
            onConfirm = ::deleteCurrentWork,
            onCancel = { confirmDelete = false; deleteError = null },
            busy = busy,
            error = deleteError
        )
        ProEffectMaskBasePositionDialog(shownEffectMaskBaseEdit, effectMaskInteraction, ::finishEffectMaskBasePosition)
        preciseTarget?.let { target ->
            ProPreciseTransformDialog(
                layer = target.layer,
                enabled = ownsLayerEdit(target),
                onDismiss = { preciseTarget = null },
                onApply = { x, y, scale, rotation ->
                    if (ownsLayerEdit(target)) {
                        val updated = target.layer.copy(x = x, y = y, scale = scale, rotationDegrees = rotation)
                        if (updated != target.layer) commit(withEditedLayer(target, updated))
                    }
                    preciseTarget = null
                }
            )
        }
        if (showHelp) ProHelpDialog(onDismiss = { showHelp = false })
    }
}

@Composable
internal fun rememberProDialogMount(owner: Any): AtomicBoolean {
    val mounted = remember(owner) { AtomicBoolean(false) }
    DisposableEffect(mounted) {
        mounted.set(true)
        onDispose { mounted.set(false) }
    }
    return mounted
}

@Composable
private fun ProRasterExportDialogs(
    state: ProProjectDialogState,
    document: ProDocument,
    linkedOutputSize: ProPixelSize?,
    safeExportSize: ProPixelSize,
    intendedExportSize: ProPixelSize,
    onRecover: (PendingExport, Boolean) -> Unit,
    onDismissRecovery: () -> Unit,
    onSettings: (ExportSettings) -> Unit,
    onSave: () -> Unit,
    onDismissExport: () -> Unit
) {
    val recoverable = state.pendingExport.value
    val opening = state.exportRecoveryOpening
    if (opening != null && recoverable != null && !state.busy.value && !state.exporting.value) {
        val mounted = rememberProDialogMount(opening)
        fun ownsRecovery() = mounted.get() && state.exportRecoveryOpening === opening &&
            state.pendingExport.value === recoverable && !state.busy.value && !state.exporting.value
        RecoverableExportDialog(
            request = recoverable,
            onRetry = {
                if (ownsRecovery() && state.exportRecoveryUnavailable.value == null) onRecover(recoverable, true)
            },
            onDiscard = { if (ownsRecovery()) onRecover(recoverable, false) },
            onDismiss = { if (ownsRecovery()) onDismissRecovery() },
            unavailable = state.exportRecoveryUnavailable.value,
            failure = state.exportFailure.value
        )
    }
    if (state.showExport.value) ExportDialog(
        settings = state.exportSettings.value,
        onSettings = onSettings,
        onSave = onSave,
        onDismiss = onDismissExport,
        originalOutput = if (document.linkedFinishes.isNotEmpty()) {
            linkedOutputSize?.let { "${it.width} × ${it.height} pixels with linked edits" }
                ?: "Output dimensions will follow the linked edits."
        } else if (safeExportSize == intendedExportSize) {
            "${safeExportSize.width} × ${safeExportSize.height} pixels"
        } else {
            "${safeExportSize.width} × ${safeExportSize.height} pixels on this device. " +
                "Project canvas: ${intendedExportSize.width} × ${intendedExportSize.height} pixels."
        }
    )
}

@Composable
private fun ProSavedProjectDialogs(
    state: ProProjectDialogState,
    workingDrafts: List<Pair<String, String>>,
    onName: (String) -> Unit,
    onSave: () -> Unit,
    onSaveRejectedAsCopy: (ProSaveRequest) -> Unit,
    onReplace: (ProSaveRequest) -> Unit,
    onCancelSave: () -> Unit,
    onNamedOpen: (String) -> Unit,
    onDraftOpen: (String) -> Unit,
    onPrepareDelete: (String) -> Unit,
    onDismissShelf: () -> Unit,
    onCloseShelf: () -> Unit,
    onConfirmDelete: (NamedProjectRef) -> Unit,
    onDismissDelete: () -> Unit
) {
    val pendingReplace = state.pendingReplace.value
    val pendingDelete = state.pendingSavedDelete.value
    val busy = state.busy.value
    val rejectedTarget = state.saveRejectedTarget.value
    val rejectedReason = state.saveRejectedReason.value
    if (state.showSave.value && pendingReplace == null && rejectedTarget != null) {
        val mounted = rememberProDialogMount(rejectedTarget)
        fun ownsRejectedTarget() = mounted.get() && state.showSave.value &&
            state.saveRejectedTarget.value === rejectedTarget && !state.busy.value && !state.exporting.value
        fun cancelRejectedTarget() { if (ownsRejectedTarget()) onCancelSave() }
        AlertDialog(
            onDismissRequest = ::cancelRejectedTarget,
            title = { Text(if (rejectedReason == ProjectSaveFailure.TARGET_CHANGED)
                "Saved Pro project changed" else "Pro project not saved") },
            text = { Text(when (rejectedReason) {
                ProjectSaveFailure.TARGET_CHANGED ->
                    "The saved project changed. Save the current work as a separate project, " +
                        "or cancel and reopen the saved project before replacing it."
                ProjectSaveFailure.FULL ->
                    "The saved Pro project list is full (12 projects). Return to edits, then use Save project as " +
                        "to choose an existing project explicitly, or delete a saved project to free a slot."
                ProjectSaveFailure.TOO_LARGE ->
                    "This project exceeds the saved edit limit. Return to edits and reduce the project before saving again. " +
                        "Your current work and previous save are kept."
                ProjectSaveFailure.INVALID_DOCUMENT -> state.saveError.value ?: ProInvalidSaveContent
                else -> ProInvalidSaveContent
            }) },
            confirmButton = {
                if (rejectedReason == ProjectSaveFailure.TARGET_CHANGED) {
                    TextButton(onClick = {
                        if (ownsRejectedTarget()) onSaveRejectedAsCopy(rejectedTarget)
                    }, enabled = !busy) { Text("Save project as", color = EditorMint) }
                } else TextButton(onClick = ::cancelRejectedTarget, enabled = !busy) {
                    Text("Return to edits", color = EditorMint)
                }
            },
            dismissButton = {
                if (rejectedReason == ProjectSaveFailure.TARGET_CHANGED)
                    TextButton(onClick = ::cancelRejectedTarget, enabled = !busy) { Text("Cancel") }
            }
        )
    } else if (state.showSave.value && pendingReplace == null) {
        val mounted = rememberProDialogMount(state)
        fun ownsSaveForm() = mounted.get() && state.showSave.value &&
            state.pendingReplace.value == null && state.saveRejectedTarget.value == null &&
            !state.busy.value && !state.exporting.value
        SaveNameDialog(
            title = "Save Pro project",
            description = when {
                busy -> "Saving project…"
                state.saveError.value != null -> state.saveError.value.orEmpty()
                else -> "Preserves individual layers, order, adjustments and local image references."
            },
            name = state.draftName.value,
            onName = { if (ownsSaveForm()) onName(it) },
            onSave = { if (ownsSaveForm()) onSave() },
            onDismiss = { if (ownsSaveForm()) onCancelSave() }
        )
    }
    pendingReplace?.let { request ->
        val mounted = rememberProDialogMount(request)
        fun ownsReplace() = mounted.get() && state.showSave.value &&
            state.pendingReplace.value === request && !state.busy.value && !state.exporting.value
        fun cancelReplace() { if (ownsReplace()) onCancelSave() }
        AlertDialog(
            onDismissRequest = ::cancelReplace,
            title = { Text("Replace saved Pro project?") },
            text = { Text("Replace “${request.name}” with the current Pro work?") },
            confirmButton = {
                TextButton(onClick = { if (ownsReplace()) onReplace(request) }, enabled = !busy) {
                    Text("Replace project", color = EditorMint)
                }
            },
            dismissButton = {
                TextButton(onClick = ::cancelReplace, enabled = !busy) { Text("Cancel") }
            }
        )
    }
    if (state.showProjects.value && pendingDelete == null) ProSavedProjectShelfDialog(
        savedNames = state.savedNames.value,
        workingDrafts = workingDrafts,
        busy = busy,
        error = state.openError.value,
        onNamedOpen = onNamedOpen,
        onDraftOpen = onDraftOpen,
        onPrepareDelete = onPrepareDelete,
        onDismiss = onDismissShelf,
        onClose = onCloseShelf
    )
    pendingDelete?.let { ref ->
        ProNamedProjectDeleteDialog(
            name = ref.name,
            busy = busy,
            onConfirm = { onConfirmDelete(ref) },
            onDismiss = onDismissDelete
        )
    }
}

// A separate composable keeps the editor's tool content out of the main Compose method.
@Composable
private fun ProLayerTopologyActions(
    locked: Boolean,
    canChangeLock: Boolean,
    clipActive: Boolean,
    canChangeClip: Boolean,
    onLock: () -> Unit,
    onClip: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        TextButton(onClick = onLock, enabled = canChangeLock,
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-layer-lock")) {
            Text(if (locked) "Unlock layer" else "Lock layer")
        }
        if (clipActive || canChangeClip) {
            TextButton(onClick = onClip, enabled = canChangeClip,
                modifier = Modifier.heightIn(min = 48.dp).testTag("pro-layer-clip")) {
                Text(if (clipActive) "Release clipping" else "Clip to layer below")
            }
        }
    }
}

@Composable
private fun ProActiveToolDeck(
    panelHeight: Dp, scrollOwner: Any?, content: @Composable ColumnScope.() -> Unit
) {
    // Replacing the effect stack with a selected mask must start that deck at its own top.
    val scrollState = key(scrollOwner) { rememberScrollState() }
    Column(Modifier.fillMaxWidth()
        .layout { measurable, constraints ->
            val deckConstraints = if (constraints.hasBoundedHeight) {
                val availableHeight = constraints.maxHeight
                val actionHeight = 48.dp.roundToPx()
                val canvasHeight = (availableHeight - actionHeight)
                    .coerceIn(1, 32.dp.roundToPx())
                val deckHeight = maxOf(56.dp.roundToPx(), (availableHeight * .67f).toInt())
                    .coerceAtMost(availableHeight - canvasHeight)
                    .coerceAtLeast(constraints.minHeight)
                constraints.copy(maxHeight = deckHeight)
            } else constraints
            val deck = measurable.measure(deckConstraints)
            layout(deck.width, deck.height) { deck.placeRelative(0, 0) }
        }
        .heightIn(max = panelHeight)
        .background(EditorSurface).testTag("pro-active-deck")
        .verticalScroll(scrollState).padding(bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
}
