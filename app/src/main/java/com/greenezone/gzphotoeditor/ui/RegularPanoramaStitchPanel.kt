package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import com.greenezone.gzphotoeditor.editor.RegularPanoramaDevelop
import com.greenezone.gzphotoeditor.editor.RegularPanoramaSource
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Private app storage for native panorama sources. */
class RegularPanoramaFileProvider : FileProvider()

internal class PreparedPanorama internal constructor(
    val uri: Uri,
    val identity: RegularPrecisionSource.Identity,
    private val file: File
) {
    /** Only the preparation owner may discard before submitting native adoption. */
    fun discard() {
        runCatching { if (Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) file.delete() }
    }
}

private data class ChosenPanoramaShot(val uri: Uri, val name: String)

private val panoramaWriter = Mutex()
private const val PANORAMA_DIRECTORY = "regular-panorama-v1"
private const val PANORAMA_FILE_LIMIT = 16
private const val PANORAMA_STORAGE_LIMIT = 128L * 1024 * 1024
private const val PANORAMA_DISK_RESERVE = 64L * 1024 * 1024

private suspend fun preparePanorama(
    context: Context, selected: List<Uri>, direction: RegularPanoramaSource.Direction, overlap: Int
): PreparedPanorama {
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
                val retained = files.filter { it.name.endsWith(".gzpano") &&
                    Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
                val maxOutput = RegularPanoramaSource.MAX_PIXELS * (4 * Float.SIZE_BYTES) + 64 * 1024
                if (retained.size >= PANORAMA_FILE_LIMIT || retained.sumOf { it.length() } > PANORAMA_STORAGE_LIMIT - maxOutput ||
                    directory.usableSpace < PANORAMA_DISK_RESERVE + maxOutput) {
                    throw IOException("There is not enough private space for another panorama.")
                }
                var total = 0L
                var totalPixels = 0L
                val sources = selected.map { uri ->
                    ensureActive()
                    require(uri.scheme == "content" && !uri.authority.isNullOrBlank())
                    try {
                        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: SecurityException) {
                        // A session-only source may still be verified for this merge.
                    }
                    val source = context.contentResolver.openInputStream(uri)?.use { input ->
                        RegularPanoramaDevelop.openShot(input, RegularPanoramaSource.MAX_INPUT_BYTES - total, ::ensureActive)
                    } ?: throw IOException("A selected panorama shot is unavailable.")
                    total += source.identity.byteLength
                    totalPixels += source.identity.width.toLong() * source.identity.height
                    require(total <= RegularPanoramaSource.MAX_INPUT_BYTES &&
                        totalPixels <= RegularPanoramaSource.MAX_TOTAL_INPUT_PIXELS) {
                        "The panorama exceeds its combined source budget."
                    }
                    RegularPanoramaDevelop.Shot(uri.toString(), source)
                }
                val prepared = RegularPanoramaDevelop.prepare(sources, direction, overlap, ::ensureActive)
                val stage = File.createTempFile("stage-", ".part", directory)
                val final = File(directory, UUID.randomUUID().toString() + ".gzpano")
                var ownsFinal = false
                try {
                    FileOutputStream(stage).use { stream ->
                        RegularPanoramaSource.write(stream, prepared.recipe, prepared.plan, ::ensureActive)
                        stream.fd.sync()
                    }
                    val identity = stage.inputStream().buffered().use { RegularPanoramaSource.open(it, checkActive = ::ensureActive) }
                        .identity
                    ensureActive()
                    NativeWorkFiles.syncDirectory(custody.filesDir)
                    Files.move(stage.toPath(), final.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    ownsFinal = true
                    NativeWorkFiles.syncDirectory(directory)
                    ensureActive()
                    val uri = FileProvider.getUriForFile(custody, custody.packageName + ".panoramastitch", final)
                    PreparedPanorama(uri, identity, final).also {
                        unsubmitted = it
                        ownsFinal = false
                    }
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

@Composable
internal fun RegularPanoramaStitchPanel(
    modifier: Modifier = Modifier,
    onCancel: () -> Unit,
    onPrepared: (PreparedPanorama) -> Boolean
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedPhotos by remember { mutableStateOf(emptyList<ChosenPanoramaShot>()) }
    var direction by remember { mutableStateOf(RegularPanoramaSource.Direction.HORIZONTAL) }
    var overlapText by remember { mutableStateOf("35") }
    var selection by remember { mutableStateOf<UUID?>(null) }
    var pickPending by remember { mutableStateOf(false) }
    var work by remember { mutableStateOf<Job?>(null) }
    var working by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (pickPending) {
            pickPending = false
            if (uris.isNotEmpty()) {
                if (uris.size !in 2..RegularPanoramaSource.MAX_INPUTS || uris.distinct().size != uris.size) {
                    status = "Select two to five distinct RGB 16-bit PNG photos."
                } else {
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
        onCancel()
    }

    BackHandler(onBack = ::cancel)
    Surface(modifier.fillMaxSize().testTag("regular-panorama-stitch-panel")) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Stitch panorama", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = ::cancel, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
            }
            Text("Use two to five same-size, opaque RGB 16-bit sRGB PNG shots with consistent exposure and white balance.")
            Text("Order adjacent shots along one row or column. Use this planar stitch for scenes that match by translation.")
            Text("The stitched image supports up to a 1,400-pixel edge and 1.2 megapixels.")
            TextButton(enabled = !working && !pickPending, onClick = {
                pickPending = true
                pick.launch(arrayOf("image/png"))
            }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Choose panorama shots…") }

            RegularPanoramaSource.Direction.entries.forEach { choice ->
                val horizontal = choice == RegularPanoramaSource.Direction.HORIZONTAL
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                    selected = direction == choice, enabled = !working, role = Role.RadioButton,
                    onClick = { direction = choice }
                ), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = direction == choice, onClick = null, enabled = !working)
                    Text(if (horizontal) "Horizontal · left to right" else "Vertical · top to bottom")
                }
            }
            OutlinedTextField(
                value = overlapText,
                onValueChange = { value -> if (value.length <= 2 && value.all { it in '0'..'9' }) overlapText = value },
                enabled = !working, singleLine = true, modifier = Modifier.fillMaxWidth(),
                label = { Text("Approximate overlap (%)") },
                supportingText = { Text("20–65% shared area between neighboring shots") }
            )
            fun moveShot(from: Int, to: Int) {
                if (!working && to in selectedPhotos.indices) {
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

            val overlap = overlapText.toIntOrNull()?.takeIf {
                it in RegularPanoramaDevelop.MIN_OVERLAP..RegularPanoramaDevelop.MAX_OVERLAP
            }
            Button(
                enabled = !working && !pickPending && selectedPhotos.size >= 2 && overlap != null,
                onClick = {
                    val owner = selection ?: return@Button
                    val inputs = selectedPhotos.map { it.uri }
                    val guide = overlap ?: return@Button
                    val order = direction
                    working = true
                    status = "Aligning and stitching…"
                    work = scope.launch {
                        var staged: PreparedPanorama? = null
                        try {
                            val candidate = preparePanorama(context, inputs, order, guide)
                            staged = candidate
                            if (selection == owner && onPrepared(candidate)) staged = null
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            if (selection == owner) status = error.message ?: "The panorama could not be built."
                        } catch (_: OutOfMemoryError) {
                            if (selection == owner) status = "There is not enough memory to build this panorama."
                        } finally {
                            staged?.discard()
                            if (selection == owner) {
                                work = null
                                working = false
                            }
                        }
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp).testTag("regular-panorama-stitch-submit")
            ) { Text("Stitch and open") }
            status?.let {
                Text(it, modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
    }
}


@Composable
internal fun RegularPanoramaPlacementDialog(source: RegularPanoramaSource, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Panorama placement") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("regular-panorama-placement"),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val bounds = source.recipe.bounds
                val horizontal = source.recipe.direction == RegularPanoramaSource.Direction.HORIZONTAL
                Text((if (horizontal) "Horizontal" else "Vertical") + " planar stitch · " +
                    bounds.width + " × " + bounds.height + " px")
                Text("Shot offsets are measured from the first photo. Uncovered corners stay transparent.")
                source.recipe.inputs.forEachIndexed { index, input ->
                    Text("Shot " + (index + 1) + " · " + input.identity.sha256.take(8) +
                        " · X " + input.position.x + " px · Y " + input.position.y + " px")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
