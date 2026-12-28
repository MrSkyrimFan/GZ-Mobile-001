package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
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
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.RegularHdrAlignment
import com.greenezone.gzphotoeditor.editor.RegularHdrDevelop
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge.MotionProtection
import com.greenezone.gzphotoeditor.editor.RegularHdrMerge.MotionRegion
import com.greenezone.gzphotoeditor.editor.RegularHdrSource
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.developedProxy
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The provider is app-private and independent of the native Pro derivative provider. */
class RegularHdrFileProvider : FileProvider()

internal class PreparedHdrMerge internal constructor(
    val uri: Uri,
    val identity: RegularPrecisionSource.Identity,
    private val file: File,
    val revisedRecipe: RegularHdrSource.Recipe? = null
) {
    /** Only the preparation owner may discard before submitting native adoption. */
    fun discard() {
        runCatching { if (Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) file.delete() }
    }
}

internal class HdrMotionPreview(val stage: PreparedHdrMerge, val image: ImageBitmap)

private class HdrPreparation(val stage: PreparedHdrMerge, val image: ImageBitmap?)

private data class ChosenBracket(
    val uri: Uri, val name: String, val stops: String = "",
    val offsetText: HdrBracketOffsetText = HdrBracketOffsetText("0", "0")
)

private val hdrWriter = Mutex()
private const val HDR_DIRECTORY = "regular-hdr-v1"
private const val HDR_FILE_LIMIT = 16
private const val HDR_STORAGE_LIMIT = 128L * 1024 * 1024
private const val HDR_DISK_RESERVE = 64L * 1024 * 1024

private suspend fun prepareHdr(
    context: Context, selected: List<Pair<Uri, Double>>, reference: Int, motionProtection: MotionProtection,
    retained: RegularHdrSource.Recipe? = null, revisedOffsets: List<RegularHdrAlignment.Offset> = emptyList(),
    motionRegion: MotionRegion? = retained?.motionRegion,
    secondaryMotionRegion: MotionRegion? = retained?.secondaryMotionRegion?.takeIf { motionRegion != null },
    manualOffsets: List<RegularHdrAlignment.Offset>? = null,
    motionReferenceSha256: String? = retained?.motionReferenceSha256,
    revisionDocument: EditDocument? = null
): HdrPreparation {
    var unsubmitted: PreparedHdrMerge? = null
    var transferred = false
    try {
        val result = withContext(Dispatchers.IO) {
            hdrWriter.withLock {
                val job = currentCoroutineContext()
                fun ensureActive() = job.ensureActive()
                require(selected.size in 2..RegularHdrSource.MAX_INPUTS && reference in selected.indices)
                require(selected.map { it.first }.distinct().size == selected.size)
                val appContext = context.applicationContext
                val directory = File(appContext.filesDir, HDR_DIRECTORY)
                NativeWorkFiles.mkdir(directory)
                val files = directory.listFiles() ?: throw IOException("The native HDR folder could not be read.")
                for (file in files) {
                    if (file.name.startsWith("stage-") && file.name.endsWith(".part") &&
                        Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) file.delete()
                }
                val retainedFiles = files.filter { it.name.endsWith(".gzhdr") &&
                    Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
                val maxOutput = RegularHdrSource.MAX_PIXELS * 3 * Float.SIZE_BYTES + 64 * 1024
                if (retainedFiles.size >= HDR_FILE_LIMIT || retainedFiles.sumOf { it.length() } > HDR_STORAGE_LIMIT - maxOutput ||
                    directory.usableSpace < HDR_DISK_RESERVE + maxOutput) {
                    throw IOException("There is not enough private space for another HDR merge.")
                }
                var total = 0L
                val sources = selected.map { (uri, stops) ->
                    ensureActive()
                    require(uri.scheme == "content" && !uri.authority.isNullOrBlank())
                    if (retained == null) {
                        try {
                            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        } catch (_: SecurityException) {
                            // A session-only source may still be verified for this merge.
                        }
                    }
                    val source = context.contentResolver.openInputStream(uri)?.use { input ->
                        RegularHdrDevelop.openBracket(input, RegularHdrSource.MAX_TOTAL_INPUT_BYTES - total, ::ensureActive)
                    } ?: throw IOException("A selected bracket photo is unavailable.")
                    total += source.identity.byteLength
                    require(total <= RegularHdrSource.MAX_TOTAL_INPUT_BYTES) { "The bracket is too large." }
                    RegularHdrDevelop.Bracket(uri.toString(), stops, source)
                }
                val prepared = if (retained == null) {
                    RegularHdrDevelop.prepare(sources, reference, motionProtection, manualOffsets, ::ensureActive)
                } else RegularHdrDevelop.revise(retained, sources, motionProtection, revisedOffsets,
                    motionRegion, secondaryMotionRegion, requireNotNull(motionReferenceSha256), ::ensureActive)
                val stage = File.createTempFile("stage-", ".part", directory)
                val final = File(directory, UUID.randomUUID().toString() + ".gzhdr")
                var ownsFinal = false
                try {
                    FileOutputStream(stage).use { stream ->
                        RegularHdrSource.write(stream, prepared.recipe, prepared.plan, ::ensureActive)
                        stream.fd.sync()
                    }
                    val verified = stage.inputStream().buffered().use {
                        RegularHdrSource.open(it, checkActive = ::ensureActive)
                    }
                    val preview = if (retained == null) null else {
                        val proxy = verified.developedProxy(480, requireNotNull(revisionDocument), ::ensureActive,
                            scratchDirectory = appContext.cacheDir)
                        Bitmap.createBitmap(proxy.straightArgb, proxy.width, proxy.height, Bitmap.Config.ARGB_8888)
                            .asImageBitmap()
                    }
                    ensureActive()
                    NativeWorkFiles.syncDirectory(appContext.filesDir)
                    Files.move(stage.toPath(), final.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    ownsFinal = true
                    NativeWorkFiles.syncDirectory(directory)
                    ensureActive()
                    val uri = FileProvider.getUriForFile(appContext, appContext.packageName + ".hdrmerge", final)
                    val preparedMerge = PreparedHdrMerge(uri, verified.identity, final, verified.recipe.takeIf { retained != null })
                    unsubmitted = preparedMerge
                    ownsFinal = false
                    HdrPreparation(preparedMerge, preview)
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

internal suspend fun prepareHdrMotionRevision(
    context: Context, source: RegularHdrSource, motionProtection: MotionProtection, stops: List<Double>,
    offsets: List<RegularHdrAlignment.Offset>, document: EditDocument,
    motionRegion: MotionRegion? = source.recipe.motionRegion,
    secondaryMotionRegion: MotionRegion? = source.recipe.secondaryMotionRegion?.takeIf { motionRegion != null },
    motionReferenceSha256: String = source.recipe.motionReferenceSha256
): HdrMotionPreview {
    val recipe = source.recipe
    require(stops.size == recipe.inputs.size && RegularHdrDevelop.coversRetainedCrop(recipe, offsets))
    val selected = recipe.inputs.zip(stops) { input, value -> Uri.parse(input.uri) to value }
    val reference = recipe.inputs.indexOfFirst { it.identity.sha256 == recipe.referenceSha256 }
    val prepared = prepareHdr(context, selected, reference, motionProtection, recipe, offsets,
        motionRegion, secondaryMotionRegion, motionReferenceSha256 = motionReferenceSha256,
        revisionDocument = document)
    return HdrMotionPreview(prepared.stage, requireNotNull(prepared.image))
}

internal suspend fun verifyHdrMotionRevision(context: Context, stage: PreparedHdrMerge) = withContext(Dispatchers.IO) {
    val coroutine = currentCoroutineContext()
    val buffer = ByteArray(32 * 1024)
    for (bracket in requireNotNull(stage.revisedRecipe).inputs) {
        coroutine.ensureActive()
        val expected = bracket.identity
        val digest = MessageDigest.getInstance("SHA-256")
        val stream = context.contentResolver.openInputStream(Uri.parse(bracket.uri))
            ?: throw IOException("A retained HDR bracket is unavailable.")
        stream.use {
            var remaining = expected.byteLength
            while (remaining > 0) {
                coroutine.ensureActive()
                val count = it.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                if (count <= 0) throw IOException("A retained HDR bracket changed.")
                remaining -= count
                digest.update(buffer, 0, count)
            }
            coroutine.ensureActive()
            if (it.read() != -1 || digest.digest().joinToString("") { byte -> "%02x".format(Locale.ROOT, byte.toInt() and 255) } != expected.sha256) {
                throw IOException("A retained HDR bracket changed.")
            }
        }
    }
}

@Composable
internal fun RegularHdrMergePanel(
    modifier: Modifier = Modifier,
    onCancel: () -> Unit,
    onPrepared: (PreparedHdrMerge) -> Boolean
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var bracket by remember { mutableStateOf(emptyList<ChosenBracket>()) }
    var reference by remember { mutableStateOf(0) }
    var manualAlignment by remember { mutableStateOf(false) }
    var protection by remember { mutableStateOf(MotionProtection.BALANCED) }
    var selection by remember { mutableStateOf<UUID?>(null) }
    var pickPending by remember { mutableStateOf(false) }
    var work by remember { mutableStateOf<Job?>(null) }
    var working by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (pickPending) {
            pickPending = false
            if (uris.isNotEmpty()) {
                if (uris.size !in 2..RegularHdrSource.MAX_INPUTS || uris.distinct().size != uris.size) {
                    status = "Select two to five distinct RGB 16-bit PNG or TIFF photos."
                } else {
                    val choice = UUID.randomUUID()
                    selection = choice
                    working = true
                    work = scope.launch {
                        try {
                            val chosen = withContext(Dispatchers.IO) {
                                uris.mapIndexed { i, uri ->
                                    ChosenBracket(uri, hdrBracketName(context, uri, i))
                                }
                            }
                            if (selection == choice) {
                                bracket = chosen
                                reference = 0
                                manualAlignment = false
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
        onCancel()
    }

    BackHandler(onBack = ::cancel)
    Surface(modifier.fillMaxSize().testTag("regular-hdr-merge-panel")) {
        Column(Modifier.fillMaxSize().imePadding().padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Merge HDR", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = ::cancel,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("regular-hdr-merge-cancel")) {
                    Text("Cancel")
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Choose two to five same-size, opaque 16-bit PNG or TIFF bracket photos in sRGB or Display P3.")
                Text("Enter exposure relative to your bracket. A brighter photo has a higher stop value. Choose the reference for motion fallback.")
                Text("Automatic alignment corrects small shifts. The merge crops to the area covered by every photo.")
                TextButton(enabled = !working && !pickPending, onClick = {
                    if (working || pickPending) return@TextButton
                    pickPending = true
                    pick.launch(arrayOf("image/png", "image/tiff", "image/x-tiff"))
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Choose bracket photos…") }

                if (bracket.isNotEmpty()) {
                    Text("Alignment")
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DockChip("Automatic", !manualAlignment, enabled = !working && !pickPending) {
                            if (!working && !pickPending) {
                                manualAlignment = false
                                status = null
                            }
                        }
                        DockChip("Manual", manualAlignment, enabled = !working && !pickPending) {
                            if (!working && !pickPending) {
                                manualAlignment = true
                                status = null
                            }
                        }
                    }
                    if (manualAlignment) {
                        Text("Set each photo's offset from the reference, up to 12 px in either direction. " +
                            "Positive values sample farther right or down in that photo.")
                    }
                }

                if (bracket.any { it.offsetText != HdrBracketOffsetText("0", "0") }) {
                    Text("Changing the reference clears all entered alignment offsets.", style = MaterialTheme.typography.bodySmall)
                }

                val offsetReference = reference
                val bracketSelection = selection
                bracket.forEachIndexed { index, photo ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                        selected = reference == index, enabled = !working, role = Role.RadioButton,
                        onClick = {
                            if (!working && !pickPending && selection == bracketSelection &&
                                index != reference && bracket.getOrNull(index)?.uri == photo.uri
                            ) {
                                reference = index
                                bracket = bracket.map { it.copy(offsetText = HdrBracketOffsetText("0", "0")) }
                                status = null
                            }
                        }
                    ).testTag("regular-hdr-reference-$index"), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = reference == index, onClick = null, enabled = !working)
                        Text(photo.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (reference == index) Text("Reference", style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedTextField(
                        value = photo.stops,
                        onValueChange = { value ->
                            val live = bracket.getOrNull(index) ?: return@OutlinedTextField
                            if (!working && !pickPending && live.uri == photo.uri && value.length <= 16) {
                                bracket = bracket.toMutableList().also { it[index] = live.copy(stops = value) }
                            }
                        },
                        enabled = !working, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Exposure stops for photo " + (index + 1)) }
                    )
                    if (manualAlignment && index != reference) {
                        fun updateOffset(value: String, horizontal: Boolean) {
                            val live = bracket.getOrNull(index) ?: return
                            if (working || pickPending || !manualAlignment || selection != bracketSelection ||
                                reference != offsetReference || live.uri != photo.uri || value.length > 3
                            ) return
                            val offset = if (horizontal) live.offsetText.copy(x = value) else live.offsetText.copy(y = value)
                            bracket = bracket.toMutableList().also { it[index] = live.copy(offsetText = offset) }
                            status = null
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = photo.offsetText.x,
                                onValueChange = { updateOffset(it, horizontal = true) },
                                enabled = !working && !pickPending, singleLine = true,
                                isError = parseHdrOffset(photo.offsetText.x) == null,
                                label = { Text("X offset (px)") },
                                modifier = Modifier.weight(1f).testTag("regular-hdr-manual-x-$index")
                            )
                            OutlinedTextField(
                                value = photo.offsetText.y,
                                onValueChange = { updateOffset(it, horizontal = false) },
                                enabled = !working && !pickPending, singleLine = true,
                                isError = parseHdrOffset(photo.offsetText.y) == null,
                                label = { Text("Y offset (px)") },
                                modifier = Modifier.weight(1f).testTag("regular-hdr-manual-y-$index")
                            )
                        }
                    }
                }

                if (bracket.isNotEmpty()) {
                    Text("Motion protection")
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (policy in MotionProtection.entries) {
                            DockChip(policy.label, protection == policy, enabled = !working && !pickPending) {
                                if (!working && !pickPending) protection = policy
                            }
                        }
                    }
                    Text("Strong favors the reference sooner where exposures disagree.",
                        style = MaterialTheme.typography.bodySmall)
                }

                val values = bracket.map { parseBracketStops(it.stops) }
                val offsetsValid = !manualAlignment || bracket.all { it.offsetText.offset() != null }
                Button(
                    enabled = !working && !pickPending && bracket.size >= 2 && values.all { it != null } &&
                        offsetsValid,
                    onClick = {
                        if (working || pickPending || bracket.size < 2 || reference !in bracket.indices) return@Button
                        val owner = selection ?: return@Button
                        val approved = bracket
                        val inputs = approved.map { it.uri to (parseBracketStops(it.stops) ?: return@Button) }
                        val anchor = reference
                        val policy = protection
                        val manual = manualAlignment
                        val offsets = if (manual) approved.map { it.offsetText.offset() ?: return@Button } else null
                        working = true
                        status = if (manual) "Merging with manual offsets…" else "Aligning and merging…"
                        work = scope.launch {
                            var staged: PreparedHdrMerge? = null
                            try {
                                val candidate = prepareHdr(
                                    context, inputs, anchor, policy, manualOffsets = offsets
                                ).stage
                                staged = candidate
                                if (selection == owner && bracket === approved && reference == anchor &&
                                    protection == policy && manualAlignment == manual && onPrepared(candidate)) staged = null
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                if (selection == owner) status = error.message ?: "The bracket could not be merged."
                            } catch (_: OutOfMemoryError) {
                                if (selection == owner) status = "There is not enough memory to merge this bracket."
                            } finally {
                                staged?.discard()
                                if (selection == owner) {
                                    work = null
                                    working = false
                                }
                            }
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("regular-hdr-merge-submit")
                ) { Text("Merge and open") }
                status?.let {
                    Text(it, modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite })
                }
            }
        }
    }
}

internal fun parseBracketStops(text: String): Double? =
    text.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it in -12.0..12.0 }

internal fun hdrBracketName(context: Context, uri: Uri, index: Int): String {
    val name = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (_: Exception) {
        null
    }
    return name?.take(100)?.takeIf(String::isNotBlank) ?: "Photo ${index + 1}"
}
