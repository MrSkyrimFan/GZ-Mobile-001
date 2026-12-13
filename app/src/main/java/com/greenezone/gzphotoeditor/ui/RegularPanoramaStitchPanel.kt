package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.RegularPanoramaDevelop
import com.greenezone.gzphotoeditor.editor.RegularPanoramaSource
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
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

/** Private app storage for native panorama sources. */
class RegularPanoramaFileProvider : FileProvider()

internal class PreparedPanorama internal constructor(
    val uri: Uri,
    val identity: RegularPrecisionSource.Identity,
    private val file: File,
    val reblendInputs: List<RegularPanoramaSource.Input>? = null,
    val verifiedReblendInputs: List<RegularPanoramaSource.Input>? = null
) {
    /** Only the preparation owner may discard before submitting native adoption. */
    fun discard() {
        runCatching { if (Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) file.delete() }
    }
}

private data class ChosenPanoramaShot(val uri: Uri, val name: String)

private data class PanoramaBlendRequest(
    val selection: UUID,
    val sources: List<Uri>,
    val direction: RegularPanoramaSource.Direction,
    val overlap: Int,
    val feather: Int,
    val manualPositions: List<RegularPanoramaSource.Position>
)

private class PanoramaPositionDraft(horizontal: Boolean) {
    var x by mutableStateOf(if (horizontal) "" else "0")
    var y by mutableStateOf(if (horizontal) "0" else "")

    fun position(): RegularPanoramaSource.Position? {
        val dx = x.toIntOrNull() ?: return null
        val dy = y.toIntOrNull() ?: return null
        val edge = RegularPanoramaSource.MAX_EDGE
        if (dx !in -edge..edge || dy !in -edge..edge) return null
        return RegularPanoramaSource.Position(dx, dy)
    }
}

private class PanoramaPreview(val request: PanoramaBlendRequest, val preparation: PanoramaPreparation)

internal class PanoramaPreparation(
    val stage: PreparedPanorama,
    val inputs: List<RegularPanoramaSource.Input>,
    val preview: ImageBitmap?
)

private val panoramaWriter = Mutex()
private const val PANORAMA_DIRECTORY = "regular-panorama-v1"
private const val PANORAMA_FILE_LIMIT = 16
private const val PANORAMA_STORAGE_LIMIT = 128L * 1024 * 1024
private const val PANORAMA_DISK_RESERVE = 64L * 1024 * 1024

private suspend fun preparePanorama(
    context: Context,
    selected: List<Uri>,
    direction: RegularPanoramaSource.Direction,
    overlap: Int,
    feather: Int,
    showPreview: Boolean,
    retained: RegularPanoramaSource? = null,
    placements: List<RegularPanoramaDevelop.Placement> = emptyList(),
    manualPositions: List<RegularPanoramaSource.Position> = emptyList(),
    seamPositions: Map<Int, Int> = retained?.recipe?.seamPositions().orEmpty(),
    excluded: Int? = null,
    turnDegrees: Int? = null
): PanoramaPreparation {
    var unsubmitted: PreparedPanorama? = null
    var transferred = false
    try {
        val result = withContext(Dispatchers.IO) {
            panoramaWriter.withLock {
                val job = currentCoroutineContext()
                fun ensureActive() = job.ensureActive()
                require(selected.size in 2..RegularPanoramaSource.MAX_INPUTS)
                require(selected.distinct().size == selected.size)
                val custody = context.applicationContext
                val directory = File(custody.filesDir, PANORAMA_DIRECTORY)
                NativeWorkFiles.mkdir(directory)
                val files = directory.listFiles() ?: throw IOException("The native panorama folder could not be read.")
                for (file in files) {
                    if (file.name.startsWith("stage-") && file.name.endsWith(".part") &&
                        Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) file.delete()
                }
                val retainedFiles = files.filter { it.name.endsWith(".gzpano") &&
                    Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
                val maxOutput = RegularPanoramaSource.MAX_PIXELS * (4 * Float.SIZE_BYTES) + 64 * 1024
                if (retainedFiles.size >= PANORAMA_FILE_LIMIT || retainedFiles.sumOf { it.length() } > PANORAMA_STORAGE_LIMIT - maxOutput ||
                    directory.usableSpace < PANORAMA_DISK_RESERVE + maxOutput) {
                    throw IOException("There is not enough private space for another panorama.")
                }
                var total = 0L
                var totalPixels = 0L
                val recordedInputs = retained?.recipe?.inputs?.let { inputs ->
                    inputs.slice(RegularPanoramaDevelop.retainedShotIndices(inputs.size, excluded))
                }
                val sources = selected.mapIndexed { index, uri ->
                    ensureActive()
                    require(uri.scheme == "content" && !uri.authority.isNullOrBlank())
                    if (!showPreview) keepPanoramaReadGrant(context, uri)
                    val source = context.contentResolver.openInputStream(uri)?.use { input ->
                        RegularPanoramaDevelop.openShot(input, RegularPanoramaSource.MAX_INPUT_BYTES - total, ::ensureActive)
                    } ?: throw IOException("A selected panorama shot is unavailable.")
                    val recorded = recordedInputs?.get(index)
                    if (recorded != null && (recorded.uri != uri.toString() || !recorded.matches(source))) {
                        throw IOException("A retained panorama shot changed.")
                    }
                    total += source.identity.byteLength
                    totalPixels += source.identity.width.toLong() * source.identity.height
                    require(total <= RegularPanoramaSource.MAX_INPUT_BYTES &&
                        totalPixels <= RegularPanoramaSource.MAX_TOTAL_INPUT_PIXELS) {
                        "The panorama exceeds its combined source budget."
                    }
                    RegularPanoramaDevelop.Shot(uri.toString(), source)
                }
                val prepared = if (retained == null) {
                    RegularPanoramaDevelop.prepare(sources, direction, overlap, feather, manualPositions, ::ensureActive)
                } else RegularPanoramaDevelop.reblend(
                    retained, sources, feather, placements, seamPositions, excluded, turnDegrees, ::ensureActive
                )
                val stage = File.createTempFile("stage-", ".part", directory)
                val final = File(directory, UUID.randomUUID().toString() + ".gzpano")
                var ownsFinal = false
                try {
                    FileOutputStream(stage).use { stream ->
                        RegularPanoramaSource.write(stream, prepared.recipe, prepared.plan, ::ensureActive)
                        stream.fd.sync()
                    }
                    val verified = stage.inputStream().buffered().use {
                        RegularPanoramaSource.open(it, checkActive = ::ensureActive)
                    }
                    val preview = if (showPreview) {
                        val display = verified.displayProxy(480, 0f, ::ensureActive)
                        Bitmap.createBitmap(display.straightArgb, display.width, display.height, Bitmap.Config.ARGB_8888).asImageBitmap()
                    } else null
                    ensureActive()
                    NativeWorkFiles.syncDirectory(custody.filesDir)
                    Files.move(stage.toPath(), final.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    ownsFinal = true
                    NativeWorkFiles.syncDirectory(directory)
                    ensureActive()
                    val uri = FileProvider.getUriForFile(custody, custody.packageName + ".panoramastitch", final)
                    // Keep the full prior ownership binding and recheck the staged contributors at publication.
                    val result = PreparedPanorama(uri, verified.identity, final, retained?.recipe?.inputs,
                        verified.recipe.inputs.takeIf { retained != null })
                    unsubmitted = result
                    ownsFinal = false
                    PanoramaPreparation(result, verified.recipe.inputs, preview)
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

internal suspend fun preparePanoramaReblend(
    context: Context, retained: RegularPanoramaSource, feather: Int,
    placements: List<RegularPanoramaDevelop.Placement> = emptyList(),
    seamPositions: Map<Int, Int> = retained.recipe.seamPositions(),
    excluded: Int? = null,
    turnDegrees: Int? = null
): PanoramaPreparation {
    val inputs = retained.recipe.inputs.let { it.slice(RegularPanoramaDevelop.retainedShotIndices(it.size, excluded)) }
    return preparePanorama(context, inputs.map { Uri.parse(it.uri) },
        retained.recipe.direction, retained.recipe.overlapGuide, feather, showPreview = true, retained = retained,
        placements = placements, seamPositions = seamPositions, excluded = excluded, turnDegrees = turnDegrees)
}

private fun keepPanoramaReadGrant(context: Context, uri: Uri) {
    try {
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    } catch (_: SecurityException) {
        // The verified composite remains usable after a session-only grant expires.
    }
}

private suspend fun recheckPanoramaPreview(context: Context, preview: PanoramaPreparation) =
    verifyPanoramaInputs(context, preview.inputs, retainReadGrants = true)

internal suspend fun verifyPanoramaReblend(context: Context, prepared: PreparedPanorama) =
    verifyPanoramaInputs(context, requireNotNull(prepared.verifiedReblendInputs), retainReadGrants = false)

private suspend fun verifyPanoramaInputs(
    context: Context, inputs: List<RegularPanoramaSource.Input>, retainReadGrants: Boolean
) {
    val coroutine = currentCoroutineContext()
    runInterruptible(Dispatchers.IO) {
        val buffer = ByteArray(32 * 1024)
        val digest = MessageDigest.getInstance("SHA-256")
        for (input in inputs) {
            coroutine.ensureActive()
            val identity = input.identity
            val source = context.contentResolver.openInputStream(Uri.parse(input.uri))
                ?: throw IOException("A previewed panorama shot is unavailable.")
            source.use {
                var remaining = identity.byteLength
                while (remaining > 0L) {
                    coroutine.ensureActive()
                    val count = it.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                    if (count <= 0) throw IOException("The previewed panorama shot changed.")
                    digest.update(buffer, 0, count)
                    remaining -= count
                }
                if (it.read() != -1) throw IOException("The previewed panorama shot changed.")
            }
            val sha256 = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            if (sha256 != identity.sha256) throw IOException("The previewed panorama shot changed.")
        }
        if (retainReadGrants) for (input in inputs) {
            coroutine.ensureActive()
            keepPanoramaReadGrant(context, Uri.parse(input.uri))
        }
    }
}

@Composable
internal fun RegularPanoramaStitchPanel(
    modifier: Modifier = Modifier,
    onCancel: () -> Unit,
    onPrepared: (PreparedPanorama) -> Boolean
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var selectedPhotos by remember { mutableStateOf(emptyList<ChosenPanoramaShot>()) }
    var direction by remember { mutableStateOf(RegularPanoramaSource.Direction.HORIZONTAL) }
    var overlapText by remember { mutableStateOf("35") }
    var featherText by remember { mutableStateOf(RegularPanoramaDevelop.DEFAULT_FEATHER_PIXELS.toString()) }
    var positionDrafts by remember { mutableStateOf(emptyList<PanoramaPositionDraft>()) }
    var preview by remember { mutableStateOf<PanoramaPreview?>(null) }
    var selection by remember { mutableStateOf<UUID?>(null) }
    var pickPending by remember { mutableStateOf(false) }
    var work by remember { mutableStateOf<Job?>(null) }
    var working by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    fun clearPreview() {
        preview?.preparation?.stage?.discard()
        preview = null
    }

    DisposableEffect(Unit) {
        onDispose {
            positionDrafts = emptyList()
            preview?.preparation?.stage?.discard()
        }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (pickPending) {
            pickPending = false
            if (uris.isNotEmpty()) {
                if (uris.size !in 2..RegularPanoramaSource.MAX_INPUTS || uris.distinct().size != uris.size) {
                    status = "Select two to five distinct panorama shots."
                } else {
                    clearPreview()
                    positionDrafts = emptyList()
                    val choice = UUID.randomUUID()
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
                                    ChosenPanoramaShot(uri, name?.take(100)?.takeIf(String::isNotBlank) ?: "Photo " + (i + 1))
                                }
                            }
                            if (selection == choice) {
                                selectedPhotos = chosen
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

    fun currentRequest(): PanoramaBlendRequest? {
        val owner = selection ?: return null
        val overlap = overlapText.toIntOrNull() ?: return null
        val feather = featherText.toIntOrNull() ?: return null
        if (overlap !in RegularPanoramaDevelop.MIN_OVERLAP..RegularPanoramaDevelop.MAX_OVERLAP ||
            feather !in 0..RegularPanoramaDevelop.MAX_FEATHER_PIXELS) return null
        val positions = positionDrafts.map { it.position() ?: return null }
        return PanoramaBlendRequest(owner, selectedPhotos.map { it.uri }, direction, overlap, feather, positions)
    }

    fun stitch(request: PanoramaBlendRequest, displayedPreview: PanoramaPreview?, previewOnly: Boolean) {
        if (working || pickPending || currentRequest() != request || preview !== displayedPreview) return
        if (displayedPreview != null && (previewOnly || displayedPreview.request != request)) return
        focus.clearFocus()
        val existing = displayedPreview?.preparation
        if (existing == null) clearPreview() else preview = null
        working = true
        status = when {
            existing != null -> "Verifying the previewed shots…"
            request.manualPositions.isNotEmpty() -> "Verifying and stitching the positioned shots…"
            else -> "Aligning and stitching…"
        }
        work = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var staged = existing?.stage
            try {
                val candidate = if (existing != null) {
                    recheckPanoramaPreview(context, existing)
                    existing
                } else {
                    preparePanorama(context, request.sources, request.direction, request.overlap, request.feather,
                        previewOnly, manualPositions = request.manualPositions)
                }
                staged = candidate.stage
                currentCoroutineContext().ensureActive()
                if (currentRequest() == request) {
                    if (previewOnly) {
                        preview = PanoramaPreview(request, candidate)
                        status = null
                        staged = null
                    } else if (onPrepared(candidate.stage)) {
                        staged = null
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (currentRequest() == request) {
                    status = if (existing != null) "A previewed shot changed or became unavailable. Build a new preview."
                        else error.message ?: "The panorama could not be built."
                }
            } catch (_: OutOfMemoryError) {
                if (currentRequest() == request) status = "There is not enough memory to build this panorama."
            } finally {
                staged?.discard()
                if (selection == request.selection) {
                    work = null
                    working = false
                }
            }
        }
    }

    BackHandler(onBack = ::cancel)
    Surface(modifier.fillMaxSize().testTag("regular-panorama-stitch-panel")) {
        Column(Modifier.fillMaxSize().imePadding().padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Stitch panorama", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = ::cancel, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
            }
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Use two to five same-size, opaque 16-bit PNG or uncompressed TIFF shots tagged sRGB or Display P3. " +
                    "Match exposure and white balance.")
                Text("Order adjacent shots along one row or column. Use this planar stitch for scenes that match by translation.")
                Text("The stitched image supports up to a 1,400-pixel edge and 1.2 megapixels.")
                TextButton(enabled = !working && !pickPending, onClick = {
                    pickPending = true
                    pick.launch(arrayOf("image/png", "image/tiff", "image/x-tiff"))
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Choose panorama shots…") }

                RegularPanoramaSource.Direction.entries.forEach { choice ->
                    val horizontal = choice == RegularPanoramaSource.Direction.HORIZONTAL
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                        selected = direction == choice, enabled = !working, role = Role.RadioButton,
                        onClick = {
                            if (!working && direction != choice) {
                                clearPreview()
                                positionDrafts = emptyList()
                                direction = choice
                            }
                        }
                    ), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = direction == choice, onClick = null, enabled = !working)
                        Text(if (horizontal) "Horizontal · left to right" else "Vertical · top to bottom")
                    }
                }
                OutlinedTextField(
                    value = overlapText,
                    onValueChange = { value ->
                        if (!working && value != overlapText && value.length <= 2 && value.all { it in '0'..'9' }) {
                            clearPreview()
                            overlapText = value
                        }
                    },
                    enabled = !working, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Approximate overlap (%)") },
                    supportingText = { Text("20–65% shared area between neighboring shots") }
                )
                OutlinedTextField(
                    value = featherText,
                    onValueChange = { value ->
                        if (!working && value != featherText && value.length <= 2 && value.all { it in '0'..'9' }) {
                            clearPreview()
                            featherText = value
                        }
                    },
                    enabled = !working, singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("regular-panorama-seam-feather"),
                    label = { Text("Seam feather (pixels)") },
                    supportingText = { Text("0–48 image pixels. 0 blends overlap with equal weights.") }
                )
                fun moveShot(from: Int, to: Int) {
                    if (!working && to in selectedPhotos.indices) {
                        clearPreview()
                        positionDrafts = emptyList()
                        selectedPhotos = selectedPhotos.toMutableList().also { entries -> entries.add(to, entries.removeAt(from)) }
                    }
                }
                selectedPhotos.forEachIndexed { index, photo ->
                    Column(Modifier.fillMaxWidth().testTag("regular-panorama-shot-" + index)) {
                        Text((index + 1).toString() + ". " + photo.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                onClick = { moveShot(index, index - 1) },
                                enabled = !working && index > 0,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("regular-panorama-move-up-" + index)
                            ) { Text("Move earlier") }
                            TextButton(
                                onClick = { moveShot(index, index + 1) },
                                enabled = !working && index < selectedPhotos.lastIndex,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("regular-panorama-move-down-" + index)
                            ) { Text("Move later") }
                        }
                    }
                }

                if (selectedPhotos.size >= 2) {
                    val displayedDrafts = positionDrafts
                    val displayedSelection = selection
                    val displayedShots = selectedPhotos
                    val displayedDirection = direction
                    val isPair = displayedShots.size == 2
                    key(displayedSelection, displayedShots, displayedDirection, displayedDrafts) {
                        val modeScope = rememberCoroutineScope()
                        TextButton(
                            onClick = {
                                if (modeScope.isActive && !working && !pickPending && selection == displayedSelection &&
                                    selectedPhotos === displayedShots && direction == displayedDirection &&
                                    positionDrafts === displayedDrafts) {
                                    clearPreview()
                                    status = null
                                    positionDrafts = if (displayedDrafts.isEmpty()) {
                                        val horizontal = displayedDirection == RegularPanoramaSource.Direction.HORIZONTAL
                                        List(displayedShots.lastIndex) { PanoramaPositionDraft(horizontal) }
                                    } else emptyList()
                                }
                            },
                            enabled = !working && !pickPending,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("regular-panorama-manual-placement")
                        ) {
                            Text(when {
                                displayedDrafts.isNotEmpty() -> "Use automatic alignment"
                                isPair -> "Set second shot position…"
                                else -> "Set shot positions…"
                            })
                        }
                    }

                    if (displayedDrafts.isNotEmpty()) {
                        Text(if (isPair) {
                            "Place the second shot relative to the first. Positive X moves right and positive Y moves down."
                        } else {
                            "Place each shot relative to the first. Positive X moves right and positive Y moves down."
                        })
                        displayedDrafts.forEachIndexed { index, draft ->
                            key(draft) {
                                fun editPosition(value: String, horizontal: Boolean) {
                                    if (working || pickPending || positionDrafts !== displayedDrafts || value.length > 5) return
                                    val before = if (horizontal) draft.x else draft.y
                                    if (before == value) return
                                    clearPreview()
                                    status = null
                                    if (horizontal) draft.x = value else draft.y = value
                                }
                                val name = if (isPair) "Second shot" else "Shot ${index + 2}"
                                val tag = if (index == 0) "regular-panorama-manual" else "regular-panorama-manual-${index + 2}"
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = draft.x, onValueChange = { editPosition(it, horizontal = true) },
                                        enabled = !working && !pickPending, singleLine = true,
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                        label = { Text("$name X (px)") },
                                        modifier = Modifier.weight(1f).testTag("$tag-x")
                                    )
                                    OutlinedTextField(
                                        value = draft.y, onValueChange = { editPosition(it, horizontal = false) },
                                        enabled = !working && !pickPending, singleLine = true,
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                        label = { Text("$name Y (px)") },
                                        modifier = Modifier.weight(1f).testTag("$tag-y")
                                    )
                                }
                            }
                        }
                    }
                }

                preview?.preparation?.preview?.let { image ->
                    Image(
                        bitmap = image,
                        contentDescription = "Panorama seam preview",
                        modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp).testTag("regular-panorama-seam-preview")
                    )
                }
            }

            val displayedRequest = currentRequest()?.takeIf { selectedPhotos.size >= 2 }
            val displayedPreview = preview
            val ready = !working && !pickPending && displayedRequest != null
            key(displayedRequest, displayedPreview) {
                val submissionScope = rememberCoroutineScope()
                fun submit(previewOnly: Boolean) {
                    if (submissionScope.isActive && displayedRequest != null) {
                        stitch(displayedRequest, displayedPreview, previewOnly)
                    }
                }
                TextButton(
                    enabled = ready && displayedPreview == null,
                    onClick = { submit(previewOnly = true) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("regular-panorama-seam-preview-action")
                ) { Text("Preview seam blend") }
                Button(
                    enabled = ready,
                    onClick = { submit(previewOnly = false) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("regular-panorama-stitch-submit")
                ) { Text(if (displayedPreview == null) "Stitch and open" else "Open previewed panorama") }
            }
            status?.let {
                Text(it, modifier = Modifier.fillMaxWidth().testTag("regular-panorama-status")
                    .semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
    }
}


@Composable
internal fun RegularPanoramaPlacementDialog(
    source: RegularPanoramaSource,
    onReblended: ((PreparedPanorama) -> Boolean)? = null,
    onDismiss: () -> Unit
) {
    var reblend by remember(source.identity) { mutableStateOf(false) }
    if (reblend && onReblended != null) {
        RegularPanoramaReblendDialog(source, onCancel = { reblend = false }, onAdopt = onReblended)
        return
    }
    RegularCompositeInspectionDialog("Panorama placement", "regular-panorama-placement", onDismiss) {
        val bounds = source.recipe.bounds
        val horizontal = source.recipe.direction == RegularPanoramaSource.Direction.HORIZONTAL
        Text((if (horizontal) "Horizontal" else "Vertical") + " planar stitch · " +
            bounds.width + " × " + bounds.height + " px")
        Text("Seam feather · " + source.recipe.feather + " px")
        if (onReblended != null) {
            TextButton(onClick = { reblend = true },
                modifier = Modifier.heightIn(min = 48.dp).testTag("regular-panorama-reblend-open")) {
                Text("Reblend seam…")
            }
        }
        Text("Shot offsets are measured from the first photo. Uncovered corners stay transparent.")
        source.recipe.inputs.forEachIndexed { index, input ->
            val turn = if (input.turnDegrees == 0) "" else " · Turn ${input.turnDegrees}°"
            Text("Shot " + (index + 1) + " · " + input.identity.sha256.take(8) +
                " · X " + input.position.x + " px · Y " + input.position.y + " px" + turn)
        }
    }
}
