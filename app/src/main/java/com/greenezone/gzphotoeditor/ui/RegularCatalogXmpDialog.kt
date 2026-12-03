package com.greenezone.gzphotoeditor.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import com.greenezone.gzphotoeditor.editor.RegularCatalogDocumentWriter
import com.greenezone.gzphotoeditor.editor.RegularCatalogStore
import com.greenezone.gzphotoeditor.editor.RegularCatalogXmp
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

internal object CatalogXmpTags {
    const val IMPORT = "regular-catalog-xmp-import"
    const val EXPORT = "regular-catalog-xmp-export"
    const val APPLY = "regular-catalog-xmp-apply"
    const val CANCEL = "regular-catalog-xmp-cancel"
}

internal data class RegularCatalogXmpSelection(
    val snapshot: RegularCatalogStore.Snapshot,
    val item: RegularCatalog.Item
)

private enum class XmpPicker { READ, WRITE }

@Composable
internal fun RegularCatalogXmpDialog(
    selection: RegularCatalogXmpSelection,
    editorSource: Uri?,
    store: RegularCatalogStore,
    onApply: (RegularCatalogXmp.Patch) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var picker by remember(selection) { mutableStateOf<XmpPicker?>(null) }
    var checking by remember(selection) { mutableStateOf(false) }
    var patch by remember(selection) { mutableStateOf<RegularCatalogXmp.Patch?>(null) }
    var status by remember(selection) { mutableStateOf<String?>(null) }
    val busy = checking || picker != null

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (picker == XmpPicker.READ) {
            picker = null
            if (uri != null) {
                checking = true
                scope.launch {
                    try {
                        val coroutine = currentCoroutineContext()
                        patch = runInterruptible(Dispatchers.IO) {
                            require(uri.scheme == "content")
                            val source = context.contentResolver.openInputStream(uri)
                                ?: throw IOException("The XMP sidecar is unavailable.")
                            source.use { RegularCatalogXmp.read(it) { coroutine.ensureActive() } }
                        }
                    } catch (canceled: CancellationException) { throw canceled }
                    catch (unsupported: RegularCatalogXmp.Malformed) { status = unsupported.message }
                    catch (_: Exception) { status = "Could not read the XMP sidecar." }
                    finally { checking = false }
                }
            }
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(RegularCatalogXmp.MIME)) { uri ->
        if (picker == XmpPicker.WRITE) {
            picker = null
            if (uri != null) {
                checking = true
                val openPhoto = editorSource
                scope.launch {
                    try {
                        val latest = (store.load() as? RegularCatalogStore.Result.Ok)?.value
                        if (latest == null || latest.identity != selection.snapshot.identity ||
                            latest.catalog.item(selection.item.id) != selection.item) {
                            status = "The catalog item changed. Reopen its XMP sidecar actions."
                            return@launch
                        }
                        val coroutine = currentCoroutineContext()
                        runInterruptible(Dispatchers.IO) {
                            val bytes = RegularCatalogXmp.write(selection.item.metadata)
                            val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
                                "%02x".format(it.toInt() and 255)
                            }
                            RegularCatalogDocumentWriter(context).publish(latest.catalog, uri, openPhoto,
                                bytes.size.toLong(), sha, { bytes.inputStream() }, { coroutine.ensureActive() })
                        }
                        status = "XMP sidecar verified."
                    } catch (canceled: CancellationException) { throw canceled }
                    catch (_: RegularCatalogDocumentWriter.UnsafeDestination) {
                        status = "Choose a new, empty document for the XMP sidecar."
                    } catch (_: RegularCatalogDocumentWriter.UnverifiedDestination) {
                        status = "XMP output could not be verified. Choose a new file to retry."
                    } catch (_: Exception) {
                        status = "Could not write the XMP sidecar."
                    } finally { checking = false }
                }
            }
        }
    }

    fun closeDialog() {
        if (!scope.isActive || checking || picker != null) return
        patch = null
        onClose()
    }

    val preview = patch
    AlertDialog(
        onDismissRequest = ::closeDialog,
        title = { Text("XMP sidecar") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 340.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(selection.item.metadata.name, style = MaterialTheme.typography.titleSmall)
                Text(status ?: if (busy) "Checking XMP sidecar…" else
                    "XMP transfers title, description, creators, credit line, default copyright notice, whole-star rating, keywords and supported color labels.",
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (preview == null) {
                    TextButton(onClick = {
                        status = null
                        picker = XmpPicker.READ
                        importer.launch(arrayOf(RegularCatalogXmp.MIME, "application/xmp+xml", "application/xml",
                            "text/xml", "application/octet-stream"))
                    }, enabled = !busy, modifier = Modifier.testTag(CatalogXmpTags.IMPORT).heightIn(min = 48.dp)) {
                        Text("Import XMP…")
                    }
                    TextButton(onClick = {
                        status = null
                        picker = XmpPicker.WRITE
                        exporter.launch(suggestedXmpName(selection.item.metadata.name))
                    }, enabled = !busy, modifier = Modifier.testTag(CatalogXmpTags.EXPORT).heightIn(min = 48.dp)) {
                        Text("Export XMP…")
                    }
                } else {
                    preview.name?.let { Text("Title · $it") }
                    preview.rating?.let { Text("Rating · ${ratingLabel(it)}") }
                    preview.color?.let { Text("Color label · ${it.label}") }
                    preview.tags?.let {
                        Text(if (it.isEmpty()) "Clear keywords" else "Keywords · " + it.sorted().joinToString(", "))
                    }
                    preview.description?.let { Text(if (it.isEmpty()) "Clear description" else "Description · $it") }
                    preview.creditLine?.let { Text(if (it.isEmpty()) "Clear credit" else "Credit · $it") }
                    preview.copyrightNotice?.let {
                        Text(if (it.isEmpty()) "Clear copyright notice" else "Copyright notice · $it")
                    }
                    preview.creators?.let {
                        Text(if (it.isEmpty()) "Clear creators" else "Creators\n" + it.joinToString("\n"))
                    }
                }
            }
        },
        confirmButton = {
            if (preview == null) {
                TextButton(onClick = ::closeDialog, enabled = !busy, modifier = Modifier.testTag(CatalogXmpTags.CANCEL)) {
                    Text("Close")
                }
            } else {
                TextButton(onClick = {
                    if (scope.isActive && patch === preview && !checking && picker == null) {
                        patch = null
                        onApply(preview)
                    }
                }, enabled = !busy, modifier = Modifier.testTag(CatalogXmpTags.APPLY)) {
                    Text("Apply metadata")
                }
            }
        },
        dismissButton = {
            if (preview != null) TextButton(onClick = { patch = null }, enabled = !busy,
                modifier = Modifier.testTag(CatalogXmpTags.CANCEL)) { Text("Cancel import") }
        }
    )
}

private fun suggestedXmpName(label: String): String {
    val stem = label.map { if (it in "\\/:*?\"<>|") '_' else it }.joinToString("")
        .take(80).dropLastWhile { Character.isHighSurrogate(it) }.trim { it.isWhitespace() || it == '.' }
    return stem.ifBlank { "Photo metadata" } + ".xmp"
}
