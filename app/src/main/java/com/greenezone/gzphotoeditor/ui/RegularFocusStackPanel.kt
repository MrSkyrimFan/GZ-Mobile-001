package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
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
import com.greenezone.gzphotoeditor.editor.RegularFocusDevelop
import com.greenezone.gzphotoeditor.editor.RegularFocusSource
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

/** Private app storage for native focus stack sources. */
class RegularFocusFileProvider : FileProvider()

internal class PreparedFocusStack internal constructor(
    val uri: Uri,
    val identity: RegularPrecisionSource.Identity,
    private val file: File
) {
    /** Only the preparation owner may discard before submitting native adoption. */
    fun discard() {
        runCatching { if (Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) file.delete() }
    }
}

private data class ChosenFocusPhoto(val uri: Uri, val name: String)

private val focusWriter = Mutex()
private const val FOCUS_DIRECTORY = "regular-focus-v1"
private const val FOCUS_FILE_LIMIT = 16
private const val FOCUS_STORAGE_LIMIT = 128L * 1024 * 1024
private const val FOCUS_DISK_RESERVE = 64L * 1024 * 1024

private suspend fun prepareFocus(
    context: Context, selected: List<Uri>, reference: Int
): PreparedFocusStack {
    var unsubmitted: PreparedFocusStack? = null
    var transferred = false
    try {
        val result = withContext(Dispatchers.IO) {
            focusWriter.withLock {
                val job = currentCoroutineContext()
                fun ensureActive() = job.ensureActive()
                require(selected.size in 2..RegularFocusSource.MAX_INPUTS && reference in selected.indices)
                require(selected.distinct().size == selected.size)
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
                    try {
                        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: SecurityException) {
                        // A session-only source may still be verified for this merge.
                    }
                    val source = context.contentResolver.openInputStream(uri)?.use { input ->
                        RegularFocusDevelop.openSlice(input, RegularFocusSource.MAX_TOTAL_INPUT_BYTES - total, ::ensureActive)
                    } ?: throw IOException("A selected focus photo is unavailable.")
                    total += source.identity.byteLength
                    require(total <= RegularFocusSource.MAX_TOTAL_INPUT_BYTES) { "The focus stack exceeds its source-byte budget." }
                    RegularFocusDevelop.Slice(uri.toString(), source)
                }
                val prepared = RegularFocusDevelop.prepare(sources, reference, ::ensureActive)
                val stage = File.createTempFile("stage-", ".part", directory)
                val final = File(directory, UUID.randomUUID().toString() + ".gzfocus")
                var ownsFinal = false
                try {
                    FileOutputStream(stage).use { stream ->
                        RegularFocusSource.write(stream, prepared.recipe, prepared.plan, ::ensureActive)
                        stream.fd.sync()
                    }
                    val identity = stage.inputStream().buffered().use { RegularFocusSource.open(it, checkActive = ::ensureActive) }
                        .identity
                    ensureActive()
                    NativeWorkFiles.syncDirectory(custody.filesDir)
                    Files.move(stage.toPath(), final.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    ownsFinal = true
                    NativeWorkFiles.syncDirectory(directory)
                    ensureActive()
                    val uri = FileProvider.getUriForFile(custody, custody.packageName + ".focusstack", final)
                    PreparedFocusStack(uri, identity, final).also {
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
internal fun RegularFocusStackPanel(
    modifier: Modifier = Modifier,
    onCancel: () -> Unit,
    onPrepared: (PreparedFocusStack) -> Boolean
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedPhotos by remember { mutableStateOf(emptyList<ChosenFocusPhoto>()) }
    var reference by remember { mutableStateOf(0) }
    var selection by remember { mutableStateOf<UUID?>(null) }
    var pickPending by remember { mutableStateOf(false) }
    var work by remember { mutableStateOf<Job?>(null) }
    var working by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (pickPending) {
            pickPending = false
            if (uris.isNotEmpty()) {
                if (uris.size !in 2..RegularFocusSource.MAX_INPUTS || uris.distinct().size != uris.size) {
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
                                    ChosenFocusPhoto(uri, name?.take(100)?.takeIf(String::isNotBlank) ?: "Photo " + (i + 1))
                                }
                            }
                            if (selection == choice) {
                                selectedPhotos = chosen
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
        onCancel()
    }

    BackHandler(onBack = ::cancel)
    Surface(modifier.fillMaxSize().testTag("regular-focus-stack-panel")) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Focus stack", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = ::cancel, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
            }
            Text("Use two to five same-size, opaque RGB 16-bit sRGB PNG photos with the same framing, exposure and white balance.")
            Text("Choose the reference for areas where the focus result is uncertain.")
            Text("Small translations are aligned automatically. The stack crops to the common area and rejects unreliable alignment.")
            TextButton(enabled = !working && !pickPending, onClick = {
                pickPending = true
                pick.launch(arrayOf("image/png"))
            }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Choose focus photos…") }

            selectedPhotos.forEachIndexed { index, photo ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                    selected = reference == index, enabled = !working, role = Role.RadioButton,
                    onClick = { reference = index }
                ), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = reference == index, onClick = null, enabled = !working)
                    Text(photo.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (reference == index) Text("Reference", style = MaterialTheme.typography.bodySmall)
                }
            }

            Button(
                enabled = !working && !pickPending && selectedPhotos.size >= 2,
                onClick = {
                    val owner = selection ?: return@Button
                    val inputs = selectedPhotos.map { it.uri }
                    val anchor = reference
                    working = true
                    status = "Aligning and stacking…"
                    work = scope.launch {
                        var staged: PreparedFocusStack? = null
                        try {
                            val candidate = prepareFocus(context, inputs, anchor)
                            staged = candidate
                            if (selection == owner && onPrepared(candidate)) staged = null
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            if (selection == owner) status = error.message ?: "The focus stack could not be built."
                        } catch (_: OutOfMemoryError) {
                            if (selection == owner) status = "There is not enough memory to build this focus stack."
                        } finally {
                            staged?.discard()
                            if (selection == owner) {
                                work = null
                                working = false
                            }
                        }
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp).testTag("regular-focus-stack-submit")
            ) { Text("Stack and open") }
            status?.let {
                Text(it, modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
    }
}

@Composable
internal fun RegularFocusMapDialog(source: RegularFocusSource, onDismiss: () -> Unit) {
    val bitmap = remember(source) {
        val map = source.focusMap(320)
        Bitmap.createBitmap(map.straightArgb, map.width, map.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Focus source map") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("regular-focus-map"),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Image(bitmap = bitmap, contentDescription = "Color-coded source selection for each stack pixel",
                    modifier = Modifier.fillMaxWidth())
                Text("Each color identifies a focus photo. Dim areas use the reference because focus was uncertain.")
                source.recipe.inputs.forEachIndexed { index, input ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(12.dp).background(Color(source.focusColor(index))))
                        val reference = if (input.identity.sha256 == source.recipe.referenceSha256) " · Reference" else ""
                        Text("Focus photo " + (index + 1) + " · " + input.identity.sha256.take(8) + reference)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
