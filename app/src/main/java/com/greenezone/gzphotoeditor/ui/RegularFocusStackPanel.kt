package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.net.Uri
import android.graphics.Bitmap
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.RegularDevelopSource
import com.greenezone.gzphotoeditor.editor.RegularFocusDevelop
import com.greenezone.gzphotoeditor.editor.RegularFocusSource
import com.greenezone.gzphotoeditor.editor.RegularFocusStack
import com.greenezone.gzphotoeditor.editor.RegularHdrAlignment
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Private app storage for native focus stack sources. */
class RegularFocusFileProvider : FileProvider()

internal class PreparedFocusStack internal constructor(
    val uri: Uri,
    val identity: RegularPrecisionSource.Identity,
    private val file: File,
    val revisedRecipe: RegularFocusSource.Recipe? = null
) {
    /** Only the preparation owner may discard before submitting native adoption. */
    fun discard() {
        runCatching { if (Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) file.delete() }
    }
}

internal data class ChosenFocusPhoto(val uri: Uri, val name: String)

private class FocusCreationRegion(val index: Int)

private data class FocusRequest(
    val owner: UUID,
    val sources: List<Uri>,
    val reference: Int,
    val manualSelections: List<RegularFocusDevelop.VerifiedManualSelection>,
    val exposure: Map<Uri, RegularFocusDevelop.VerifiedExposure>,
    val offsets: List<RegularHdrAlignment.Offset>?,
    val rotation: RegularFocusDevelop.ManualRotation?
)

private data class FocusPreparation(val staged: PreparedFocusStack, val proof: RegularFocusPreview?)
private data class FocusPreviewCandidate(
    val request: FocusRequest, val staged: PreparedFocusStack, val proof: RegularFocusPreview
)

private data class FocusDonorRotation(val sourceSha256: String, val quarterDegrees: Int)

private sealed interface FocusRevision {
    val retained: RegularFocusSource.Recipe

    data class Regions(
        override val retained: RegularFocusSource.Recipe, val regions: List<RegularFocusStack.ManualRegion>
    ) : FocusRevision

    data class Exposure(
        override val retained: RegularFocusSource.Recipe, val sourceSha256: String, val quarterStops: Int
    ) : FocusRevision

    data class Alignment(
        override val retained: RegularFocusSource.Recipe, val offsets: Map<String, RegularHdrAlignment.Offset>
    ) : FocusRevision

    data class Rotation(
        override val retained: RegularFocusSource.Recipe, val donor: FocusDonorRotation
    ) : FocusRevision

    data class Exclusion(
        override val retained: RegularFocusSource.Recipe, val revised: RegularFocusSource.Recipe
    ) : FocusRevision
}

private val focusWriter = Mutex()
private const val FOCUS_DIRECTORY = "regular-focus-v1"
private const val FOCUS_FILE_LIMIT = 16
private const val FOCUS_STORAGE_LIMIT = 128L * 1024 * 1024
private const val FOCUS_DISK_RESERVE = 64L * 1024 * 1024

private suspend fun prepareFocus(
    context: Context,
    selected: List<Uri>,
    reference: Int,
    manualSelections: List<RegularFocusDevelop.VerifiedManualSelection>,
    exposure: Map<Uri, RegularFocusDevelop.VerifiedExposure>,
    previewOnly: Boolean,
    revision: FocusRevision? = null,
    manualOffsets: List<RegularHdrAlignment.Offset>? = null,
    manualRotation: RegularFocusDevelop.ManualRotation? = null
): FocusPreparation {
    var unsubmitted: PreparedFocusStack? = null
    var transferred = false
    try {
        val result = withContext(Dispatchers.IO) {
            focusWriter.withLock {
                val job = currentCoroutineContext()
                fun ensureActive() = job.ensureActive()
                require(selected.size in 2..RegularFocusSource.MAX_INPUTS && reference in selected.indices)
                require(selected.distinct().size == selected.size)
                require(exposure.keys.all { it in selected && it != selected[reference] })
                val custody = context.applicationContext
                val directory = File(custody.filesDir, FOCUS_DIRECTORY)
                NativeWorkFiles.mkdir(directory)
                val files = directory.listFiles() ?: throw IOException("The native focus stack folder could not be read.")
                for (file in files) {
                    if (file.name.startsWith("stage-") && file.name.endsWith(".part") &&
                        Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) file.delete()
                }
                val retained = files.filter { it.name.endsWith(".gzfocus") &&
                    Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
                val maxOutput = RegularFocusSource.MAX_PIXELS * (3 * Float.SIZE_BYTES + 1) + 64 * 1024
                if (retained.size >= FOCUS_FILE_LIMIT || retained.sumOf { it.length() } > FOCUS_STORAGE_LIMIT - maxOutput ||
                    directory.usableSpace < FOCUS_DISK_RESERVE + maxOutput) {
                    throw IOException("There is not enough private space for another focus stack.")
                }
                var total = 0L
                val sources = selected.map { uri ->
                    ensureActive()
                    require(uri.scheme == "content" && !uri.authority.isNullOrBlank())
                    if (!previewOnly) holdFocusReadGrant(context, uri)
                    val source = readFocusPhoto(context, uri, RegularFocusSource.MAX_TOTAL_INPUT_BYTES - total, ::ensureActive)
                    total += source.identity.byteLength
                    require(total <= RegularFocusSource.MAX_TOTAL_INPUT_BYTES) { "The focus stack exceeds its source-byte budget." }
                    RegularFocusDevelop.Slice(uri.toString(), source, exposure[uri])
                }
                val prepared = when (revision) {
                    null -> RegularFocusDevelop.prepare(
                        sources, reference, manualSelections, manualOffsets, manualRotation, ::ensureActive
                    )
                    is FocusRevision.Regions ->
                        RegularFocusDevelop.reviseRegion(revision.retained, sources, revision.regions, ::ensureActive)
                    is FocusRevision.Exposure -> RegularFocusDevelop.reviseExposure(
                        revision.retained, sources, revision.sourceSha256, revision.quarterStops, ::ensureActive
                    )
                    is FocusRevision.Alignment -> RegularFocusDevelop.reviseAlignment(
                        revision.retained, sources, revision.offsets, ::ensureActive
                    )
                    is FocusRevision.Rotation -> RegularFocusDevelop.reviseRotation(
                        revision.retained, sources, revision.donor.sourceSha256, revision.donor.quarterDegrees, ::ensureActive
                    )
                    is FocusRevision.Exclusion -> RegularFocusDevelop.reviseExclusion(
                        revision.retained, revision.revised, sources, ::ensureActive
                    )
                }
                val stage = File.createTempFile("stage-", ".part", directory)
                val final = File(directory, UUID.randomUUID().toString() + ".gzfocus")
                var ownsFinal = false
                try {
                    FileOutputStream(stage).use { stream ->
                        RegularFocusSource.write(stream, prepared.recipe, prepared.plan, ::ensureActive)
                        stream.fd.sync()
                    }
                    val inspected = stage.inputStream().buffered().use {
                        RegularFocusSource.open(it, checkActive = ::ensureActive)
                    }
                    val proof = if (previewOnly) RegularFocusPreview.from(inspected, ::ensureActive) else null
                    ensureActive()
                    NativeWorkFiles.syncDirectory(custody.filesDir)
                    Files.move(stage.toPath(), final.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    ownsFinal = true
                    NativeWorkFiles.syncDirectory(directory)
                    ensureActive()
                    val uri = FileProvider.getUriForFile(custody, custody.packageName + ".focusstack", final)
                    val staged = PreparedFocusStack(uri, inspected.identity, final, inspected.recipe.takeIf { revision != null })
                    unsubmitted = staged
                    ownsFinal = false
                    FocusPreparation(staged, proof)
                } finally {
                    stage.delete()
                    if (ownsFinal) final.delete()
                }
            }
        }
        currentCoroutineContext().ensureActive()
        transferred = true
        return result
    } finally {
        if (!transferred) unsubmitted?.discard()
    }
}

private suspend fun prepareFocusRevision(context: Context, revision: FocusRevision): FocusPreparation {
    val recipe = if (revision is FocusRevision.Exclusion) revision.revised else revision.retained
    return prepareFocus(context, recipe.inputs.map { Uri.parse(it.uri) },
        recipe.inputs.indexOfFirst { it.identity.sha256 == recipe.referenceSha256 },
        manualSelections = emptyList(), exposure = emptyMap(), previewOnly = true, revision = revision)
}

private fun readFocusPhoto(
    context: Context, uri: Uri, remainingBytes: Long, checkActive: () -> Unit
): RegularDevelopSource {
    checkActive()
    require(uri.scheme == "content" && !uri.authority.isNullOrBlank())
    return context.contentResolver.openInputStream(uri)?.use { input ->
        RegularFocusDevelop.openSlice(input, remainingBytes, checkActive)
    } ?: throw IOException("A selected focus photo is unavailable.")
}

private suspend fun verifyFocusPhotoIdentity(context: Context, uri: Uri): RegularPrecisionSource.Identity {
    val job = currentCoroutineContext()
    return focusWriter.withLock {
        runInterruptible(Dispatchers.IO) {
            readFocusPhoto(context, uri, RegularFocusSource.MAX_TOTAL_INPUT_BYTES) { job.ensureActive() }.identity
        }
    }
}

@Composable
internal fun RegularFocusStackPanel(
    modifier: Modifier = Modifier,
    onCancel: () -> Unit,
    onPrepared: (PreparedFocusStack) -> Boolean
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedPhotos by remember { mutableStateOf(emptyList<ChosenFocusPhoto>()) }
    var manualOffsets by remember { mutableStateOf<List<RegularHdrAlignment.Offset>?>(null) }
    var manualRotation by remember { mutableStateOf<RegularFocusDevelop.ManualRotation?>(null) }
    val zeroOffset = RegularHdrAlignment.Offset(0, 0)
    var manualSelections by remember { mutableStateOf(emptyList<RegularFocusDevelop.VerifiedManualSelection>()) }
    var editingRegion by remember { mutableStateOf<FocusCreationRegion?>(null) }
    var exposure by remember { mutableStateOf(emptyMap<Uri, RegularFocusDevelop.VerifiedExposure>()) }
    var exposurePhoto by remember { mutableStateOf<ChosenFocusPhoto?>(null) }
    var reference by remember { mutableStateOf(0) }
    var selection by remember { mutableStateOf<UUID?>(null) }
    var pickPending by remember { mutableStateOf(false) }
    var work by remember { mutableStateOf<Job?>(null) }
    var working by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<FocusPreviewCandidate?>(null) }

    fun clearPreview() {
        val previous = preview
        preview = null
        previous?.staged?.discard()
    }

    fun currentRequest(): FocusRequest? {
        val owner = selection ?: return null
        if (selectedPhotos.size < 2 || reference !in selectedPhotos.indices) return null
        return FocusRequest(
            owner, selectedPhotos.map { it.uri }, reference, manualSelections, exposure, manualOffsets, manualRotation
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            selection = null
            work?.cancel()
            clearPreview()
        }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (pickPending) {
            pickPending = false
            if (uris.isNotEmpty()) {
                if (uris.size !in 2..RegularFocusSource.MAX_INPUTS || uris.distinct().size != uris.size) {
                    status = "Select two to five distinct 16-bit RGB PNG or TIFF photos."
                } else {
                    val choice = UUID.randomUUID()
                    clearPreview()
                    selection = choice
                    working = true
                    work = scope.launch {
                        try {
                            val chosen = withContext(Dispatchers.IO) {
                                uris.mapIndexed { i, uri ->
                                    val name = try {
                                        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME),
                                            null, null, null)?.use { cursor ->
                                            if (cursor.moveToFirst()) cursor.getString(0) else null
                                        }
                                    } catch (_: Exception) {
                                        null
                                    }
                                    ChosenFocusPhoto(uri, name?.take(100)?.takeIf(String::isNotBlank) ?: "Photo " + (i + 1))
                                }
                            }
                            if (selection == choice) {
                                selectedPhotos = chosen
                                manualOffsets = null
                                manualRotation = null
                                manualSelections = emptyList()
                                editingRegion = null
                                exposure = emptyMap()
                                exposurePhoto = null
                                reference = 0
                                status = null
                            }
                        } finally {
                            if (selection == choice) {
                                work = null
                                working = false
                            }
                        }
                    }
                }
            }
        }
    }

    fun cancel() {
        selection = null
        work?.cancel()
        clearPreview()
        onCancel()
    }

    fun verifyManualRegion(target: FocusCreationRegion, correction: RegularFocusDevelop.ManualSelection) {
        val owner = selection ?: return
        val region = target.index
        if (editingRegion !== target || working || pickPending || region !in 0..manualSelections.size ||
            region >= RegularFocusStack.MAX_MANUAL_REGIONS ||
            selectedPhotos.none { it.uri.toString() == correction.sourceUri }) return
        val source = Uri.parse(correction.sourceUri)
        editingRegion = null
        working = true
        status = "Verifying the selected focus photo…"
        work = scope.launch {
            try {
                val measured = verifyFocusPhotoIdentity(context, source)
                currentCoroutineContext().ensureActive()
                if (selection == owner) {
                    val verified = RegularFocusDevelop.VerifiedManualSelection(correction, measured)
                    if (manualSelections.getOrNull(region) != verified) {
                        clearPreview()
                        manualSelections = manualSelections.toMutableList().apply {
                            if (region == size) add(verified) else this[region] = verified
                        }
                    }
                    status = null
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                if (selection == owner) status = "The selected focus photo could not be verified."
            } catch (_: OutOfMemoryError) {
                if (selection == owner) status = "There is not enough memory to verify this focus photo."
            } finally {
                if (selection == owner) {
                    work = null
                    working = false
                }
            }
        }
    }

    fun verifyExposure(photo: ChosenFocusPhoto, quarters: Int) {
        val owner = selection ?: return
        if (exposurePhoto != photo || working || pickPending || editingRegion != null ||
            photo !in selectedPhotos || selectedPhotos.getOrNull(reference) == photo) return
        exposurePhoto = null
        if (quarters == 0) {
            if (photo.uri in exposure) clearPreview()
            exposure = exposure - photo.uri
            status = null
            return
        }
        working = true
        status = "Verifying the photo for exposure correction…"
        work = scope.launch {
            try {
                val identity = verifyFocusPhotoIdentity(context, photo.uri)
                currentCoroutineContext().ensureActive()
                if (selection == owner && photo in selectedPhotos && selectedPhotos.getOrNull(reference) != photo) {
                    val verified = RegularFocusDevelop.VerifiedExposure(identity, quarters)
                    if (exposure[photo.uri] != verified) clearPreview()
                    exposure = exposure + (photo.uri to verified)
                    status = null
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: OutOfMemoryError) {
                if (selection == owner) status = "There is not enough memory to verify this focus photo."
            } catch (_: Exception) {
                if (selection == owner) status = "The photo for exposure correction could not be verified."
            } finally {
                if (selection == owner) {
                    work = null
                    working = false
                }
            }
        }
    }

    fun submit(previewOnly: Boolean, displayedRequest: FocusRequest?, displayedPreview: FocusPreviewCandidate?) {
        if (working || pickPending || editingRegion != null || exposurePhoto != null) return
        val request = displayedRequest ?: return
        if (currentRequest() != request || preview !== displayedPreview ||
            (displayedPreview != null && displayedPreview.request != request)
        ) return
        val retained = displayedPreview
        if (previewOnly && retained != null) return
        if (retained == null) clearPreview()
        working = true
        status = if (retained != null) "Verifying the previewed focus photos…" else "Aligning and stacking…"
        work = scope.launch {
            var staged: PreparedFocusStack? = null
            try {
                if (retained != null) {
                    if (preview !== retained || currentRequest() != request) return@launch
                    staged = retained.staged
                    preview = null
                    verifyFocusPreviewInputs(context, retained.proof)
                    if (currentRequest() == request) {
                        if (onPrepared(retained.staged)) staged = null
                        else status = "The current photo changed. Open Focus stack again."
                    }
                } else {
                    val prepared = prepareFocus(context, request.sources, request.reference, request.manualSelections,
                        request.exposure, previewOnly, manualOffsets = request.offsets,
                        manualRotation = request.rotation)
                    staged = prepared.staged
                    if (currentRequest() == request) {
                        if (previewOnly) {
                            preview = FocusPreviewCandidate(request, prepared.staged, requireNotNull(prepared.proof))
                            status = null
                            staged = null
                        } else if (onPrepared(prepared.staged)) staged = null
                        else status = "The current photo changed. Open Focus stack again."
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (selection == request.owner) status = error.message ?: "The focus stack could not be built."
            } catch (_: OutOfMemoryError) {
                if (selection == request.owner) status = "There is not enough memory to build this focus stack."
            } finally {
                staged?.discard()
                if (selection == request.owner) {
                    work = null
                    working = false
                }
            }
        }
    }

    BackHandler(onBack = ::cancel)
    Surface(modifier.fillMaxSize().testTag("regular-focus-stack-panel")) {
        Column(Modifier.fillMaxSize().imePadding().padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Focus stack", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = ::cancel, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
            }
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Use two to five same-size, opaque 16-bit PNG or TIFF photos tagged sRGB or Display P3. Match framing and white balance.")
                Text("Choose a reference at the desired exposure. Its correction stays at 0 EV. Correct other photos by up to 2 EV when needed.")
                Text("Automatic alignment corrects small shifts. The stack crops to the area covered by every photo.")
                TextButton(enabled = !working && !pickPending, onClick = {
                    if (working || pickPending || editingRegion != null || exposurePhoto != null) return@TextButton
                    pickPending = true
                    pick.launch(arrayOf("image/png", "image/tiff", "image/x-tiff"))
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Choose focus photos…") }

                val alignmentRequest = currentRequest()
                if (alignmentRequest != null) {
                    val canAlign = !working && !pickPending && editingRegion == null && exposurePhoto == null
                    Text("Alignment")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DockChip("Automatic", manualOffsets == null, enabled = canAlign) {
                            if (!working && !pickPending && editingRegion == null && exposurePhoto == null &&
                                currentRequest() == alignmentRequest && manualOffsets != null
                            ) {
                                clearPreview()
                                manualOffsets = null
                                manualRotation = null
                                status = null
                            }
                        }
                        DockChip("Manual", manualOffsets != null, enabled = canAlign) {
                            if (!working && !pickPending && editingRegion == null && exposurePhoto == null &&
                                currentRequest() == alignmentRequest && manualOffsets == null
                            ) {
                                clearPreview()
                                manualOffsets = List(selectedPhotos.size) { zeroOffset }
                                status = null
                            }
                        }
                    }
                    if (manualOffsets != null) {
                        Text("Set each photo's offset from the reference. Positive values sample farther right or down.")
                        Text("Only one photo can be rotated at a time. Rotation may trim the edges of the stack.")
                    }
                }
                if (manualOffsets?.any { it != zeroOffset } == true || manualRotation != null ||
                    preview != null || exposure.isNotEmpty()) {
                    Text("Changing the reference clears any manual offsets, rotation and preview. " +
                        "The new reference's exposure correction resets to 0 EV.",
                        style = MaterialTheme.typography.bodySmall)
                }
                selectedPhotos.forEachIndexed { index, photo ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                        selected = reference == index, enabled = !working, role = Role.RadioButton,
                        onClick = {
                            if (!working && !pickPending && exposurePhoto == null && editingRegion == null &&
                                selectedPhotos.getOrNull(index) == photo && reference != index) {
                                clearPreview()
                                reference = index
                                if (manualOffsets != null) manualOffsets = List(selectedPhotos.size) { zeroOffset }
                                manualRotation = null
                                exposure = exposure - photo.uri
                                status = null
                            }
                        }
                    ), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = reference == index, onClick = null, enabled = !working)
                        Text(photo.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (reference == index) Text("Reference", style = MaterialTheme.typography.bodySmall)
                    }
                    if (reference != index) {
                        if (alignmentRequest?.offsets != null) {
                            val offsets = alignmentRequest.offsets
                            val offset = offsets[index]
                            val canAlign = !working && !pickPending && editingRegion == null && exposurePhoto == null
                            fun applyOffset(value: RegularHdrAlignment.Offset) {
                                if (working || pickPending || editingRegion != null || exposurePhoto != null ||
                                    currentRequest() != alignmentRequest || value == offset
                                ) return
                                clearPreview()
                                manualOffsets = offsets.toMutableList().also { it[index] = value }
                                status = null
                            }
                            FocusAlignmentAxis("x", offset.dx, "regular-focus-create-$index", canAlign) {
                                applyOffset(offset.copy(dx = it))
                            }
                            FocusAlignmentAxis("y", offset.dy, "regular-focus-create-$index", canAlign) {
                                applyOffset(offset.copy(dy = it))
                            }
                            val rotation = alignmentRequest.rotation
                            val angle = rotation?.takeIf { it.sourceIndex == index }?.quarterDegrees ?: 0
                            val canRotate = canAlign && (rotation == null || rotation.sourceIndex == index)
                            FocusAlignmentRotation(angle, canRotate, "regular-focus-create-$index") { value ->
                                if (!canRotate || working || pickPending || editingRegion != null ||
                                    exposurePhoto != null || currentRequest() != alignmentRequest || value == angle
                                ) return@FocusAlignmentRotation
                                clearPreview()
                                manualRotation = if (value == 0) null else RegularFocusDevelop.ManualRotation(index, value)
                                status = null
                            }
                        }
                        val stored = exposure[photo.uri]
                        TextButton(enabled = !working && !pickPending, onClick = {
                            if (!working && !pickPending && editingRegion == null && reference != index) exposurePhoto = photo
                        }, modifier = Modifier.heightIn(min = 48.dp).testTag("regular-focus-exposure-" + index)) {
                            Text(if (stored == null) "Set exposure…" else
                                "Exposure correction · " + focusExposureLabel(stored.quarterStops))
                        }
                    }
                }

                if (selectedPhotos.size >= 2) {
                    val regionCount = minOf(manualSelections.size + 1, RegularFocusStack.MAX_MANUAL_REGIONS)
                    repeat(regionCount) { index ->
                        val correction = manualSelections.getOrNull(index)
                        val tag = if (index == 0) "regular-focus-region" else "regular-focus-region-2"
                        val name = if (index == 0) "focus region" else "second focus region"
                        TextButton(
                            enabled = !working && !pickPending,
                            onClick = {
                                if (!working && !pickPending && exposurePhoto == null && editingRegion == null) {
                                    editingRegion = FocusCreationRegion(index)
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp).testTag(tag)
                        ) { Text(if (correction == null) "${if (index == 0) "Set" else "Add"} $name…"
                            else "Edit $name…") }
                        if (correction != null) {
                            val source = selectedPhotos.firstOrNull { it.uri.toString() == correction.selection.sourceUri }?.name
                            Text((if (index == 0) "Region source · " else "Second region source · ") +
                                (source ?: "Selected photo"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            TextButton(enabled = !working && !pickPending, onClick = {
                                if (!working && !pickPending && manualSelections.getOrNull(index) === correction) {
                                    clearPreview()
                                    manualSelections = manualSelections.filterIndexed { position, _ -> position != index }
                                }
                            }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Clear $name") }
                        }
                    }
                    if (manualSelections.size == RegularFocusStack.MAX_MANUAL_REGIONS) {
                        Text("The second focus region takes precedence where the regions overlap.")
                        val shownRequest = currentRequest()
                        val shownPreview = preview
                        key(shownRequest, shownPreview?.staged) {
                            val priorityScope = rememberCoroutineScope()
                            TextButton(
                                enabled = !working && !pickPending && editingRegion == null && exposurePhoto == null,
                                onClick = {
                                    if (!priorityScope.isActive || working || pickPending ||
                                        editingRegion != null || exposurePhoto != null || shownRequest == null ||
                                        currentRequest() != shownRequest || preview !== shownPreview) return@TextButton
                                    clearPreview()
                                    manualSelections = shownRequest.manualSelections.drop(1) +
                                        shownRequest.manualSelections.first()
                                    status = null
                                },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("regular-focus-creation-priority")
                            ) { Text("Give first focus region priority") }
                        }
                    }
                }
                preview?.let { current ->
                    RegularFocusPreviewDisplay(current.proof, selectedPhotos, !working && !pickPending,
                        discardLabel = "Discard preview", onDiscard = {
                            if (!working && !pickPending && preview === current) {
                                clearPreview()
                                status = null
                            }
                        })
                }
            }

            val footerRequest = currentRequest()
            val footerPreview = preview
            val canStack = !working && !pickPending && footerRequest != null
            key(footerRequest, footerPreview?.staged) {
                val footerScope = rememberCoroutineScope()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (footerRequest != null && footerPreview == null) {
                        TextButton(onClick = {
                            if (footerScope.isActive) submit(true, footerRequest, footerPreview)
                        }, enabled = canStack,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("regular-focus-preview-build")) {
                            Text("Preview stack")
                        }
                    }
                    Button(onClick = {
                        if (footerScope.isActive) submit(false, footerRequest, footerPreview)
                    }, enabled = canStack,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("regular-focus-stack-submit")) {
                        Text(if (footerPreview != null) "Open previewed stack" else "Stack and open")
                    }
                }
            }
            status?.let {
                Text(it, modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
    }
    exposurePhoto?.let { photo ->
        RegularFocusExposureDialog(photo.name, exposure[photo.uri]?.quarterStops ?: 0,
            onCancel = { exposurePhoto = null }, onApply = { verifyExposure(photo, it) })
    }
    editingRegion?.takeIf { reference in selectedPhotos.indices }?.let { target ->
        RegularFocusRegionDialog(
            selectedPhotos, manualSelections.getOrNull(target.index)?.selection,
            defaultSource = selectedPhotos[reference].uri.toString(),
            onCancel = { if (editingRegion === target) editingRegion = null },
            onApply = { verifyManualRegion(target, it) }
        )
    }
}

private enum class FocusInputRevisionKind { EXPOSURE, ALIGNMENT, EXCLUSION }
private class FocusInputRevisionTarget(
    val index: Int, val kind: FocusInputRevisionKind, val clearAssignedRegions: Boolean = false
)

@Composable
internal fun RegularFocusMapDialog(
    source: RegularFocusSource,
    onAdoptRevision: ((PreparedFocusStack) -> Boolean)? = null,
    onDismiss: () -> Unit
) {
    var revising by remember(source) { mutableStateOf(false) }
    var inputTarget by remember(source) { mutableStateOf<FocusInputRevisionTarget?>(null) }
    val manualRegions = source.recipe.manualRegions
    val canRevise = onAdoptRevision != null && RegularFocusDevelop.canReviseRegion(source.recipe)
    if (revising && canRevise && onAdoptRevision != null) {
        FocusRegionRevisionDialog(source, onAdoptRevision) { revising = false }
        return
    }
    val target = inputTarget
    if (target != null && canRevise && onAdoptRevision != null) {
        key(target) {
            fun adopt(stage: PreparedFocusStack) = inputTarget === target && onAdoptRevision(stage)
            fun dismiss() { if (inputTarget === target) inputTarget = null }
            when (target.kind) {
                FocusInputRevisionKind.ALIGNMENT -> FocusAlignmentRevisionDialog(source, target.index, ::adopt, ::dismiss)
                FocusInputRevisionKind.EXPOSURE -> FocusExposureRevisionDialog(source, target.index, ::adopt, ::dismiss)
                FocusInputRevisionKind.EXCLUSION -> {
                    val donor = source.recipe.inputs[target.index]
                    val revised = remember(source, target) {
                        checkNotNull(RegularFocusDevelop.excludingDonor(
                            source.recipe, donor.identity.sha256, clearAssignedRegions = target.clearAssignedRegions
                        ))
                    }
                    val photo = "Focus photo ${target.index + 1}"
                    val change = if (target.clearAssignedRegions) {
                        "Exclude $photo and clear its manual regions in this copy."
                    } else {
                        "Exclude $photo."
                    }
                    FocusInputRevisionPreview(
                        FocusRevision.Exclusion(source.recipe, revised),
                        "Revised focus photos", "regular-focus-exclusion-revision",
                        "$change The original stack stays available.",
                        ::adopt, ::dismiss
                    )
                }
            }
        }
        return
    }
    val bitmap = remember(source) {
        val map = source.focusMap(320)
        Bitmap.createBitmap(map.straightArgb, map.width, map.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    RegularCompositeInspectionDialog("Focus source map", "regular-focus-map", onDismiss) {
        Image(bitmap = bitmap, contentDescription = "Color-coded source selection for each stack pixel",
            modifier = Modifier.fillMaxWidth().heightIn(max = 215.dp))
        Text("Each color identifies a focus photo. Dim areas use the reference because focus was uncertain.")
        manualRegions.forEach { manual ->
            val index = source.recipe.inputs.indexOfFirst { it.identity.sha256 == manual.sourceSha256 }
            val rect = manual.region
            val single = manualRegions.size == 1
            val label = if (single) "Manual region" else "Manual region ${manual.id}"
            val tag = if (single) "regular-focus-manual-map" else "regular-focus-manual-map-${manual.id}"
            val donor = if (single) "Lightened area · Manual source" else label
            Text("$donor: Focus photo ${index + 1}", modifier = Modifier.testTag(tag))
            Text("$label · ${rect.left}, ${rect.top} to ${rect.right}, ${rect.bottom} px")
        }
        if (canRevise) {
            TextButton(onClick = { if (inputTarget == null) revising = true },
                modifier = Modifier.testTag("regular-focus-region-revise")) {
                Text(when (manualRegions.size) {
                    0 -> "Add focus region…"
                    1 -> "Revise focus region…"
                    else -> "Revise focus regions…"
                })
            }
        }
        source.recipe.inputs.forEachIndexed { index, input ->
            val isReference = input.identity.sha256 == source.recipe.referenceSha256
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(12.dp).background(Color(source.focusColor(index))))
                val reference = if (isReference) " · Reference" else ""
                val correction = if (input.exposureQuarterStops == 0) "" else
                    " · Exposure " + focusExposureLabel(input.exposureQuarterStops)
                Text("Focus photo " + (index + 1) + " · " + input.identity.sha256.take(8) + reference + correction)
            }
            if (canRevise && !isReference) {
                TextButton(
                    onClick = { if (!revising && inputTarget == null) inputTarget = FocusInputRevisionTarget(index, FocusInputRevisionKind.EXPOSURE) },
                    modifier = Modifier.testTag("regular-focus-exposure-revise-$index")
                ) {
                    Text("Revise exposure for photo ${index + 1}…")
                }
                TextButton(
                    onClick = { if (!revising && inputTarget == null) inputTarget = FocusInputRevisionTarget(index, FocusInputRevisionKind.ALIGNMENT) },
                    modifier = Modifier.testTag("regular-focus-alignment-revise-$index")
                ) {
                    Text("Revise alignment for photo ${index + 1}…")
                }
                val hasAssignedRegions = manualRegions.any { it.sourceSha256 == input.identity.sha256 }
                if (RegularFocusDevelop.excludingDonor(
                        source.recipe, input.identity.sha256, clearAssignedRegions = hasAssignedRegions
                    ) != null
                ) {
                    val tag = if (hasAssignedRegions) "regular-focus-assigned-exclusion-revise-$index"
                        else "regular-focus-exclusion-revise-$index"
                    TextButton(
                        onClick = {
                            if (!revising && inputTarget == null) {
                                inputTarget = FocusInputRevisionTarget(
                                    index, FocusInputRevisionKind.EXCLUSION, clearAssignedRegions = hasAssignedRegions
                                )
                            }
                        },
                        modifier = Modifier.testTag(tag)
                    ) {
                        Text(if (hasAssignedRegions) "Exclude photo ${index + 1} and clear its manual regions…"
                            else "Exclude photo ${index + 1}…")
                    }
                }
            }
        }
    }
}

@Composable
private fun FocusExposureRevisionDialog(
    source: RegularFocusSource, index: Int, onAdopt: (PreparedFocusStack) -> Boolean, onDismiss: () -> Unit
) {
    val input = source.recipe.inputs[index]
    val photoName = "Focus photo ${index + 1} · ${input.identity.sha256.take(8)}"
    var requested by remember { mutableStateOf<Int?>(null) }
    val correction = requested
    if (correction == null) {
        RegularFocusExposureDialog(
            photoName, input.exposureQuarterStops,
            onCancel = { if (requested == null) onDismiss() },
            onApply = {
                if (requested == null) {
                    if (it == input.exposureQuarterStops) onDismiss() else requested = it
                }
            }
        )
        return
    }

    FocusInputRevisionPreview(FocusRevision.Exposure(source.recipe, input.identity.sha256, correction),
        "Revised focus exposure", "regular-focus-exposure-revision", "$photoName · ${focusExposureLabel(correction)}",
        onAdopt, onDismiss)
}

private class FocusAlignmentDraft(
    val index: Int, val offsets: Map<String, RegularHdrAlignment.Offset> = emptyMap(),
    val rotation: FocusDonorRotation? = null
)

@Composable
private fun FocusAlignmentRevisionDialog(
    source: RegularFocusSource, index: Int, onAdopt: (PreparedFocusStack) -> Boolean, onDismiss: () -> Unit
) {
    val recipe = source.recipe
    val donors = remember(recipe) { recipe.inputs.withIndex().filter { it.value.identity.sha256 != recipe.referenceSha256 } }
    val rotatedDonor = remember(recipe) { donors.singleOrNull { it.value.angleQuarterDegrees != 0 } }
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf(FocusAlignmentDraft(index)) }
    var previewRequested by remember { mutableStateOf(false) }
    val displayed = draft
    val rotation = displayed.rotation
    if (previewRequested) {
        val frozen = if (rotation != null) FocusRevision.Rotation(recipe, rotation)
            else FocusRevision.Alignment(recipe, displayed.offsets)
        val summary = donors.mapNotNull { (donorIndex, donor) ->
            val hash = donor.identity.sha256
            val change = when {
                rotation != null && rotation.sourceSha256 == hash -> "Rotation " + focusAngleLabel(rotation.quarterDegrees)
                else -> displayed.offsets[hash]?.let { offset -> "X ${offset.dx}, Y ${offset.dy} px" }
            }
            change?.let { "Focus photo ${donorIndex + 1} · ${hash.take(8)} · $it" }
        }.joinToString("\n")
        FocusInputRevisionPreview(frozen, "Revised focus alignment", "regular-focus-alignment-revision",
            summary, onAdopt, onDismiss)
        return
    }

    val input = recipe.inputs[displayed.index]
    val hash = input.identity.sha256
    val proposed = displayed.offsets[hash] ?: input.offset
    val angle = rotation?.takeIf { it.sourceSha256 == hash }?.quarterDegrees ?: input.angleQuarterDegrees
    val rotationOwner = rotation?.sourceSha256 ?: rotatedDonor?.value?.identity?.sha256
    val canRotate = displayed.offsets.isEmpty() && (rotationOwner == null || rotationOwner == hash)
    val changed = displayed.offsets.isNotEmpty() || rotation != null
    val canPreview = when {
        rotation != null -> RegularFocusDevelop.canReviseRotation(recipe, rotation.sourceSha256, rotation.quarterDegrees)
        displayed.offsets.isNotEmpty() -> RegularFocusDevelop.canReviseAlignment(recipe, displayed.offsets)
        else -> false
    }
    fun isCurrentDraft() = scope.isActive && !previewRequested && draft === displayed
    fun update(offset: RegularHdrAlignment.Offset) {
        if (!isCurrentDraft() || rotation != null) return
        val next = if (offset == input.offset) displayed.offsets - hash else displayed.offsets + (hash to offset)
        draft = FocusAlignmentDraft(displayed.index, next)
    }
    fun updateRotation(quarterDegrees: Int) {
        if (!isCurrentDraft() || !canRotate) return
        val next = if (quarterDegrees == input.angleQuarterDegrees) null else FocusDonorRotation(hash, quarterDegrees)
        draft = FocusAlignmentDraft(displayed.index, rotation = next)
    }

    RegularCompositeInspectionDialog("Revise focus alignment", "regular-focus-alignment",
        { if (!previewRequested) onDismiss() }) {
        Text("Focus photo ${displayed.index + 1} · ${hash.take(8)}")
        Text("The reference and saved crop stay fixed. Preview rotation separately from offsets.")
        if (donors.size > 1) {
            donors.forEach { (donorIndex, donor) ->
                val donorHash = donor.identity.sha256
                val suffix = if (donorHash in displayed.offsets || donorHash == rotation?.sourceSha256) " · adjusted" else ""
                FilterChip(selected = donorIndex == displayed.index, onClick = {
                    if (isCurrentDraft() && donorIndex != displayed.index) {
                        draft = FocusAlignmentDraft(donorIndex, displayed.offsets, rotation)
                    }
                }, label = { Text("Focus photo ${donorIndex + 1}$suffix") },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("regular-focus-alignment-source-$donorIndex"))
            }
        }
        key(displayed) {
            FocusAlignmentAxis("x", proposed.dx, enabled = rotation == null) { update(proposed.copy(dx = it)) }
            FocusAlignmentAxis("y", proposed.dy, enabled = rotation == null) { update(proposed.copy(dy = it)) }
            if (rotationOwner != null && rotationOwner != hash) {
                Text("Set the other photo’s rotation to zero before rotating this photo.")
            }
            FocusAlignmentRotation(angle, canRotate, onChange = ::updateRotation)
            if (changed && !canPreview) {
                Text("This alignment would leave part of the saved crop uncovered.")
            }
            Button(onClick = {
                if (isCurrentDraft() && canPreview) previewRequested = true
            }, enabled = canPreview, modifier = Modifier.testTag("regular-focus-alignment-preview")) {
                Text("Preview revised alignment")
            }
        }
    }
}

private fun focusAngleLabel(quarterDegrees: Int): String =
    String.format(java.util.Locale.ROOT, "%.2f°", quarterDegrees * .25)

@Composable
private fun FocusAlignmentRotation(
    value: Int, enabled: Boolean, tag: String = "regular-focus-alignment", onChange: (Int) -> Unit
) {
    val limit = RegularFocusDevelop.MAX_ROTATION_QUARTERS
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Rotation: " + focusAngleLabel(value), modifier = Modifier.weight(1f))
        TextButton(onClick = { if (value > -limit) onChange(value - 1) },
            enabled = enabled && value > -limit,
            modifier = Modifier.testTag("$tag-rotation-minus")) { Text("−0.25°") }
        TextButton(onClick = { if (value < limit) onChange(value + 1) },
            enabled = enabled && value < limit,
            modifier = Modifier.testTag("$tag-rotation-plus")) { Text("+0.25°") }
    }
}

@Composable
private fun FocusAlignmentAxis(
    axis: String, value: Int, tag: String = "regular-focus-alignment", enabled: Boolean = true,
    onChange: (Int) -> Unit
) {
    val limit = RegularHdrAlignment.MAX_SHIFT
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("${axis.uppercase()} offset: $value px", modifier = Modifier.weight(1f))
        TextButton(onClick = { if (value > -limit) onChange(value - 1) }, enabled = enabled && value > -limit,
            modifier = Modifier.testTag("$tag-$axis-minus")) { Text("−1 px") }
        TextButton(onClick = { if (value < limit) onChange(value + 1) }, enabled = enabled && value < limit,
            modifier = Modifier.testTag("$tag-$axis-plus")) { Text("+1 px") }
    }
}

@Composable
private fun FocusInputRevisionPreview(
    revision: FocusRevision, title: String, tag: String, summary: String,
    onAdopt: (PreparedFocusStack) -> Boolean, onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var preview by remember(revision) { mutableStateOf<FocusPreparation?>(null) }
    var status by remember(revision) { mutableStateOf<String?>(null) }
    DisposableEffect(revision) {
        onDispose {
            preview?.staged?.discard()
            preview = null
        }
    }
    LaunchedEffect(revision) {
        var unsubmitted: FocusPreparation? = null
        try {
            val prepared = prepareFocusRevision(context, revision)
            unsubmitted = prepared
            currentCoroutineContext().ensureActive()
            preview = prepared
            unsubmitted = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            status = "Could not verify the retained focus photos or prepare a copy. Your focus stack is unchanged."
        } catch (_: OutOfMemoryError) {
            status = "There is not enough memory to prepare this focus copy."
        } finally {
            unsubmitted?.staged?.discard()
        }
    }

    RegularCompositeInspectionDialog(title, tag, onDismiss) {
        Text(summary)
        status?.let { Text(it, modifier = Modifier.testTag("$tag-status")) }
        val rendered = preview
        if (rendered != null) {
            RegularFocusPreviewDisplay(requireNotNull(rendered.proof), emptyList(), canDiscard = true,
                discardLabel = "Discard revision", onDiscard = onDismiss)
            Button(onClick = {
                if (preview === rendered) {
                    preview = null
                    if (!onAdopt(rendered.staged)) {
                        rendered.staged.discard()
                        status = "This focus stack changed. Open its source map again."
                    }
                }
            }, modifier = Modifier.testTag("$tag-adopt")) {
                Text("Open revised copy")
            }
        } else if (status == null) {
            Text("Verifying and stacking retained photos…")
        }
    }
}

private data class FocusRegionDraft(
    val id: Int, val sourceSha256: String? = null, val bounds: RegularFocusStack.Region? = null
) {
    fun toManualRegion(): RegularFocusStack.ManualRegion? {
        val source = sourceSha256 ?: return null
        val region = bounds ?: return null
        return RegularFocusStack.ManualRegion(source, region, id)
    }
}

@Composable
private fun FocusRegionRevisionDialog(
    source: RegularFocusSource, onAdopt: (PreparedFocusStack) -> Boolean, onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val original = source.recipe.manualRegions
    var drafts by remember(source) {
        mutableStateOf(original.map { FocusRegionDraft(it.id, it.sourceSha256, it.region) }
            .ifEmpty { listOf(FocusRegionDraft(1)) })
    }
    var selectedId by remember(source) { mutableStateOf(drafts.first().id) }
    var editingBounds by remember(source) { mutableStateOf(false) }
    var preview by remember(source) { mutableStateOf<FocusPreparation?>(null) }
    var working by remember(source) { mutableStateOf(false) }
    var status by remember(source) { mutableStateOf<String?>(null) }

    fun discardPreview() {
        preview?.staged?.discard()
        preview = null
    }
    DisposableEffect(source) { onDispose { discardPreview() } }

    fun replaceDrafts(next: List<FocusRegionDraft>) {
        if (working || drafts == next) return
        discardPreview()
        status = null
        drafts = next
    }

    fun updateDraft(next: FocusRegionDraft) =
        replaceDrafts(drafts.map { if (it.id == next.id) next else it })

    fun canPrioritize(draft: FocusRegionDraft): Boolean =
        !working && !editingBounds && draft.id == selectedId && draft in drafts &&
            draft.toManualRegion() != null && drafts.lastOrNull { it.toManualRegion() != null }?.id != draft.id

    fun prioritize(draft: FocusRegionDraft) {
        if (!scope.isActive || !canPrioritize(draft)) return
        replaceDrafts(drafts.filterNot { it.id == draft.id } + draft)
    }

    fun requestedRegions(): List<RegularFocusStack.ManualRegion> = drafts.mapNotNull(FocusRegionDraft::toManualRegion)

    fun canPreview(requested: List<RegularFocusStack.ManualRegion>): Boolean =
        !working && !editingBounds && requested != original &&
            drafts.none { it.sourceSha256 != null && it.bounds == null }

    fun canAppend(): Boolean =
        !working && drafts.size < RegularFocusStack.MAX_MANUAL_REGIONS &&
            drafts.all { it.toManualRegion() != null }

    fun appendRegion() {
        if (!canAppend()) return
        val id = (1..RegularFocusStack.MAX_MANUAL_REGIONS).first { next -> drafts.none { it.id == next } }
        replaceDrafts(drafts + FocusRegionDraft(id))
        selectedId = id
    }

    fun render() {
        val requested = requestedRegions()
        if (!canPreview(requested) || preview != null) return
        status = null
        working = true
        scope.launch {
            var staged: FocusPreparation? = null
            try {
                val prepared = prepareFocusRevision(context, FocusRevision.Regions(source.recipe, requested))
                staged = prepared
                currentCoroutineContext().ensureActive()
                if (requestedRegions() == requested) {
                    preview = prepared
                    staged = null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = "Could not verify the retained focus photos or prepare a copy. Your focus stack is unchanged."
            } catch (_: OutOfMemoryError) {
                status = "There is not enough memory to prepare this focus copy."
            } finally {
                staged?.staged?.discard()
                working = false
            }
        }
    }

    val selected = drafts.first { it.id == selectedId }
    val bounds = selected.bounds
    if (editingBounds) {
        val crop = source.recipe.crop
        RegularFocusPixelBoundsDialog(bounds ?: RegularFocusStack.Region(0, 0, crop.width, crop.height),
            crop.width, crop.height,
            onCancel = { editingBounds = false },
            onApply = { newBounds ->
                updateDraft(selected.copy(bounds = newBounds))
                editingBounds = false
            })
        return
    }
    val title = when (original.size) {
        0 -> "Add focus region"
        1 -> "Revise focus region"
        else -> "Revise focus regions"
    }
    RegularCompositeInspectionDialog(title, "regular-focus-region-revision", onDismiss) {
        if (drafts.size > 1) {
            Text("The last region supplies pixels where regions overlap.")
            drafts.forEach { draft ->
                key(draft.id) {
                    FilterChip(selected = selectedId == draft.id, onClick = { selectedId = draft.id }, enabled = !working,
                        label = { Text("Region ${draft.id}") },
                        modifier = Modifier.testTag("regular-focus-region-revision-slot-${draft.id}"))
                }
            }
            val displayedDrafts = drafts
            val displayedPreview = preview
            key(selected.id, displayedDrafts, displayedPreview?.staged, working) {
                val priorityScope = rememberCoroutineScope()
                TextButton(
                    onClick = {
                        if (priorityScope.isActive && drafts === displayedDrafts && preview === displayedPreview) {
                            prioritize(selected)
                        }
                    }, enabled = canPrioritize(selected),
                    modifier = Modifier.testTag("regular-focus-region-revision-priority")
                ) { Text("Give region priority") }
            }
        }
        if (selected.sourceSha256 != null) {
            if (bounds != null) Text("Region · ${bounds.left}, ${bounds.top} to ${bounds.right}, ${bounds.bottom} px")
            TextButton(enabled = !working, onClick = { if (!working) editingBounds = true },
                modifier = Modifier.testTag("regular-focus-region-revision-bounds")) {
                Text(if (bounds == null) "Set region bounds…" else "Change region bounds…")
            }
        }
        Text(if (selected.sourceSha256 == null && bounds == null) "Choose a retained photo and set the region bounds."
            else "Choose which retained photo supplies the region.")
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterChip(
                selected = selected.sourceSha256 == null,
                onClick = { updateDraft(selected.copy(sourceSha256 = null)) }, enabled = !working,
                label = { Text(if (drafts.size == 1) "Automatic selection" else "Clear selected region") },
                modifier = Modifier.testTag("regular-focus-region-revision-auto")
            )
            source.recipe.inputs.forEachIndexed { index, input ->
                val reference = if (input.identity.sha256 == source.recipe.referenceSha256) " · Reference" else ""
                FilterChip(selected = selected.sourceSha256 == input.identity.sha256,
                    onClick = { updateDraft(selected.copy(sourceSha256 = input.identity.sha256)) },
                    enabled = !working, label = { Text("Focus photo ${index + 1}" + reference) },
                    modifier = Modifier.testTag("regular-focus-region-revision-source-$index"))
            }
        }
        if (canAppend()) {
            TextButton(onClick = ::appendRegion, modifier = Modifier.testTag("regular-focus-region-revision-append")) {
                Text("Add another focus region…")
            }
        }
        if (working) Text("Verifying and stacking retained photos…")
        status?.let { Text(it, modifier = Modifier.testTag("regular-focus-region-revision-status")) }
        val rendered = preview
        if (rendered == null) {
            Button(onClick = ::render, enabled = canPreview(requestedRegions()),
                modifier = Modifier.testTag("regular-focus-region-revision-preview")) {
                Text(if (drafts.size == 1) "Preview revised region" else "Preview revised regions")
            }
        } else {
            RegularFocusPreviewDisplay(requireNotNull(rendered.proof), emptyList(), canDiscard = !working,
                discardLabel = "Clear preview", onDiscard = ::discardPreview)
            Text("Region edits stay in this draft.", style = MaterialTheme.typography.bodySmall)
            Button(onClick = {
                if (!working && preview === rendered) {
                    preview = null
                    if (!onAdopt(rendered.staged)) {
                        rendered.staged.discard()
                        status = "This focus stack changed. Open its source map again."
                    }
                }
            }, enabled = !working, modifier = Modifier.testTag("regular-focus-region-revision-adopt")) {
                Text("Open revised copy")
            }
        }
    }
}
