package com.greenezone.gzphotoeditor.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.DngSensor
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16Reader
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import com.greenezone.gzphotoeditor.editor.RegularCatalogDocumentWriter
import com.greenezone.gzphotoeditor.editor.RegularCatalogSourceBytes
import com.greenezone.gzphotoeditor.editor.RegularCatalogStore
import com.greenezone.gzphotoeditor.editor.RegularCatalogXmp
import com.greenezone.gzphotoeditor.editor.RegularJpegIptc
import com.greenezone.gzphotoeditor.editor.RegularJpegXmp
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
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

internal enum class CatalogMetadataOrigin(val title: String, val description: String) {
    SIDECAR("XMP sidecar",
        "XMP transfers title, headline, description, creators, credit line, default copyright notice, whole-star rating, keywords and supported color labels."),
    ORIGINAL_IPTC("IPTC from original JPEG",
        "Review supported IPTC fields from the original photo and choose which to apply."),
    ORIGINAL_XMP("XMP from original JPEG",
        "Review supported metadata embedded in the original before applying any fields.");

    fun titleFor(format: RegularPrecisionFormat?): String {
        return when {
            this == ORIGINAL_IPTC && format == RegularPrecisionFormat.TIFF16 -> "IPTC from original TIFF"
            this == ORIGINAL_XMP && format == RegularPrecisionFormat.TIFF16 -> "XMP from original TIFF"
            this == ORIGINAL_XMP && format == RegularPrecisionFormat.PNG16 -> "XMP from original PNG"
            this == ORIGINAL_IPTC && format == RegularPrecisionFormat.DNG -> "IPTC from original DNG"
            this == ORIGINAL_XMP && format == RegularPrecisionFormat.DNG -> "XMP from original DNG"
            else -> title
        }
    }
}

internal class RegularCatalogXmpSelection(
    val snapshot: RegularCatalogStore.Snapshot,
    val item: RegularCatalog.Item,
    val origin: CatalogMetadataOrigin
) {
    val fromOriginal: Boolean get() = origin != CatalogMetadataOrigin.SIDECAR
    var picker by mutableStateOf<XmpPicker?>(null)
    var checking by mutableStateOf(fromOriginal)
    val isWorking: Boolean get() = checking || picker != null
}

internal enum class XmpPicker { READ, WRITE }

private enum class XmpField { TITLE, RATING, COLOR, KEYWORDS, DESCRIPTION, HEADLINE, CREDIT, COPYRIGHT, CREATORS }

private class XmpFieldSelection(val included: Set<XmpField>)

private class XmpImportPreview(private val patch: RegularCatalogXmp.Patch, replaceKeywords: Boolean = false) {
    val fields = buildMap {
        patch.name?.let { put(XmpField.TITLE, "Title · $it") }
        patch.rating?.let { put(XmpField.RATING, "Rating · ${ratingLabel(it)}") }
        patch.color?.let { put(XmpField.COLOR, "Color label · ${it.label}") }
        patch.tags?.let {
            val label = when {
                it.isEmpty() -> "Clear keywords"
                replaceKeywords -> "Replace keywords"
                else -> "Keywords"
            }
            put(XmpField.KEYWORDS, if (it.isEmpty()) label else "$label · " + it.sorted().joinToString(", "))
        }
        patch.description?.let {
            put(XmpField.DESCRIPTION, if (it.isEmpty()) "Clear description" else "Description · $it")
        }
        patch.headline?.let { put(XmpField.HEADLINE, if (it.isEmpty()) "Clear headline" else "Headline · $it") }
        patch.creditLine?.let { put(XmpField.CREDIT, if (it.isEmpty()) "Clear credit" else "Credit · $it") }
        patch.copyrightNotice?.let {
            put(XmpField.COPYRIGHT, if (it.isEmpty()) "Clear copyright notice" else "Copyright notice · $it")
        }
        patch.creators?.let {
            put(XmpField.CREATORS, if (it.isEmpty()) "Clear creators" else "Creators\n" + it.joinToString("\n"))
        }
    }
    var selection by mutableStateOf(XmpFieldSelection(
        if (replaceKeywords) fields.keys - XmpField.KEYWORDS else fields.keys.toSet()
    ))
        private set

    fun setIncluded(field: XmpField, displayed: Boolean, include: Boolean) {
        val current = selection.included
        if (displayed != (field in current) || displayed == include) return
        selection = XmpFieldSelection(if (include) current + field else current - field)
    }

    fun selectedPatch(selection: Set<XmpField>): RegularCatalogXmp.Patch = patch.copy(
        name = patch.name.takeIf { XmpField.TITLE in selection },
        rating = patch.rating.takeIf { XmpField.RATING in selection },
        color = patch.color.takeIf { XmpField.COLOR in selection },
        tags = patch.tags.takeIf { XmpField.KEYWORDS in selection },
        description = patch.description.takeIf { XmpField.DESCRIPTION in selection },
        headline = patch.headline.takeIf { XmpField.HEADLINE in selection },
        creditLine = patch.creditLine.takeIf { XmpField.CREDIT in selection },
        copyrightNotice = patch.copyrightNotice.takeIf { XmpField.COPYRIGHT in selection },
        creators = patch.creators.takeIf { XmpField.CREATORS in selection }
    )
}

@Composable
internal fun RegularCatalogXmpDialog(
    selection: RegularCatalogXmpSelection,
    editorSource: Uri?,
    store: RegularCatalogStore,
    ownsSelection: () -> Boolean,
    onApply: (RegularCatalogXmp.Patch) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var draft by remember(selection) { mutableStateOf<XmpImportPreview?>(null) }
    var status by remember(selection) { mutableStateOf<String?>(null) }
    val busy = selection.isWorking
    fun ownsReview(): Boolean = scope.isActive && ownsSelection()
    val original = selection.snapshot.catalog.sourceAsset(selection.item.sourceAssetId)
    val title = selection.origin.titleFor(original?.precisionFormat)

    LaunchedEffect(selection) {
        if (!selection.fromOriginal) return@LaunchedEffect
        val readFailure = "Could not read $title."
        try {
            val source = original ?: throw IOException("The catalog original is unavailable.")
            val supportsOriginal = when (source.precisionFormat) {
                null, RegularPrecisionFormat.TIFF16, RegularPrecisionFormat.DNG -> true
                RegularPrecisionFormat.PNG16 -> selection.origin == CatalogMetadataOrigin.ORIGINAL_XMP
                else -> false
            }
            if (!supportsOriginal) throw IOException("This original format does not support the selected metadata.")

            val (patch, notice) = readVerifiedCatalogBytes(context, Uri.parse(source.uri),
                CatalogMediaIdentity(source.sha256, source.byteLength)) { stage, _, check ->
                when (selection.origin) {
                    CatalogMetadataOrigin.ORIGINAL_IPTC -> {
                        val format = when (source.precisionFormat) {
                            RegularPrecisionFormat.TIFF16 -> "TIFF"
                            RegularPrecisionFormat.DNG -> "DNG"
                            else -> "JPEG"
                        }
                        val inspection = when (source.precisionFormat) {
                            RegularPrecisionFormat.TIFF16 -> {
                                val packet = PrecisionTiff16Reader.readEmbeddedIptc(stage, check)
                                packet?.let { RegularJpegIptc.readDatasets(it, check) } ?: RegularJpegIptc.Inspection(null)
                            }
                            RegularPrecisionFormat.DNG -> DngSensor.readEmbeddedIptc(stage, check)
                            else -> stage.inputStream().use { RegularJpegIptc.read(it, check) }
                        }
                        inspection.patch to when {
                            inspection.keywordsUnavailable ->
                                "The $format's IPTC keywords exceed Catalog limits or contain unsupported text."
                            inspection.patch == null ->
                                "No supported IPTC fields were found in this $format."
                            else -> null
                        }
                    }
                    CatalogMetadataOrigin.ORIGINAL_XMP -> {
                        val (packet, format) = when (source.precisionFormat) {
                            RegularPrecisionFormat.TIFF16 -> PrecisionTiff16Reader.readEmbeddedXmp(stage, check) to "TIFF"
                            RegularPrecisionFormat.DNG -> DngSensor.readEmbeddedXmp(stage, check) to "DNG"
                            RegularPrecisionFormat.PNG16 ->
                                stage.inputStream().use { PrecisionPng16.readEmbeddedXmp(it, check) } to "PNG"
                            else -> stage.inputStream().use { RegularJpegXmp.read(it, check) } to "JPEG"
                        }
                        packet?.inputStream()?.use { RegularCatalogXmp.read(it, check) } to
                            if (packet == null) "No standard XMP packet was found in this $format." else null
                    }
                    CatalogMetadataOrigin.SIDECAR -> error("Original metadata input required.")
                }
            }
            if (ownsReview()) {
                status = notice
                patch?.let {
                    draft = XmpImportPreview(it, replaceKeywords = selection.item.metadata.tags.isNotEmpty())
                }
            }
        } catch (canceled: CancellationException) { throw canceled }
        catch (error: IOException) { status = error.message ?: readFailure }
        catch (_: Exception) { status = readFailure }
        finally { selection.checking = false }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (ownsReview() && selection.picker == XmpPicker.READ) {
            selection.picker = null
            if (uri != null) {
                selection.checking = true
                scope.launch {
                    try {
                        val coroutine = currentCoroutineContext()
                        val imported = runInterruptible(Dispatchers.IO) {
                            require(uri.scheme == "content")
                            val source = context.contentResolver.openInputStream(uri)
                                ?: throw IOException("The XMP sidecar is unavailable.")
                            source.use { RegularCatalogXmp.read(it) { coroutine.ensureActive() } }
                        }
                        draft = XmpImportPreview(imported)
                    } catch (canceled: CancellationException) { throw canceled }
                    catch (unsupported: RegularCatalogXmp.Malformed) { status = unsupported.message }
                    catch (_: Exception) { status = "Could not read the XMP sidecar." }
                    finally { selection.checking = false }
                }
            }
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(RegularCatalogXmp.MIME)) { uri ->
        if (ownsReview() && selection.picker == XmpPicker.WRITE) {
            selection.picker = null
            if (uri != null) {
                selection.checking = true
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
                    } finally { selection.checking = false }
                }
            }
        }
    }

    fun closeDialog() {
        if (!ownsReview() || selection.isWorking) return
        draft = null
        onClose()
    }

    fun ownsPreview(preview: XmpImportPreview): Boolean =
        ownsReview() && draft === preview && !selection.isWorking

    fun applyPreview(preview: XmpImportPreview, displayed: XmpFieldSelection) {
        val included = displayed.included
        if (!ownsPreview(preview) || included.isEmpty() || preview.selection !== displayed) return
        val patch = preview.selectedPatch(included)
        if (!selection.fromOriginal) {
            draft = null
            onApply(patch)
            return
        }

        val source = original ?: return
        selection.checking = true
        scope.launch {
            try {
                val coroutine = currentCoroutineContext()
                val intact = runInterruptible(Dispatchers.IO) {
                    context.contentResolver.openInputStream(Uri.parse(source.uri))?.use {
                        RegularCatalogSourceBytes.matches(it, source.sha256, source.byteLength, ByteArray(64 * 1024)) {
                            coroutine.ensureActive()
                        }
                    } == true
                }
                if (ownsReview() && draft === preview && preview.selection === displayed) {
                    draft = null
                    if (intact) onApply(patch)
                    else status = "The catalog original changed or became unavailable."
                }
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) {
                if (draft === preview) {
                    draft = null
                    status = "The catalog original changed or became unavailable."
                }
            } finally { selection.checking = false }
        }
    }

    val preview = draft
    AlertDialog(
        onDismissRequest = ::closeDialog,
        title = { Text(title) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 340.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(selection.item.metadata.name, style = MaterialTheme.typography.titleSmall)
                Text(status ?: when {
                    busy -> if (selection.fromOriginal) "Checking the catalog original…" else "Checking XMP sidecar…"
                    preview != null -> "Choose which metadata to apply."
                    else -> selection.origin.description
                }, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (preview == null) {
                    if (!selection.fromOriginal) {
                        TextButton(onClick = {
                            if (!ownsReview() || selection.isWorking || draft != null) return@TextButton
                            status = null
                            selection.picker = XmpPicker.READ
                            importer.launch(arrayOf(RegularCatalogXmp.MIME, "application/xmp+xml", "application/xml",
                                "text/xml", "application/octet-stream"))
                        }, enabled = !busy, modifier = Modifier.testTag(CatalogXmpTags.IMPORT).heightIn(min = 48.dp)) {
                            Text("Import XMP…")
                        }
                        TextButton(onClick = {
                            if (!ownsReview() || selection.isWorking || draft != null) return@TextButton
                            status = null
                            selection.picker = XmpPicker.WRITE
                            exporter.launch(suggestedXmpName(selection.item.metadata.name))
                        }, enabled = !busy, modifier = Modifier.testTag(CatalogXmpTags.EXPORT).heightIn(min = 48.dp)) {
                            Text("Export XMP…")
                        }
                    }
                } else {
                    key(preview) {
                        for ((field, label) in preview.fields) {
                            val checked = field in preview.selection.included
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .testTag("regular-catalog-xmp-field-${field.name.lowercase()}")
                                    .toggleable(value = checked, enabled = !busy, role = Role.Checkbox) { include ->
                                        if (ownsPreview(preview)) preview.setIncluded(field, checked, include)
                                    },
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(checked, onCheckedChange = null, enabled = !busy)
                                Text(label, modifier = Modifier.weight(1f))
                            }
                        }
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
                val displayed = preview.selection
                val included = displayed.included
                key(preview, displayed) {
                    TextButton(onClick = { applyPreview(preview, displayed) },
                        enabled = !busy && included.isNotEmpty(), modifier = Modifier.testTag(CatalogXmpTags.APPLY)) {
                        Text("Apply metadata")
                    }
                }
            }
        },
        dismissButton = {
            if (preview != null) {
                key(preview) {
                    TextButton(onClick = {
                        if (ownsPreview(preview)) {
                            if (selection.fromOriginal) closeDialog() else draft = null
                        }
                    }, enabled = !busy, modifier = Modifier.testTag(CatalogXmpTags.CANCEL)) { Text("Cancel import") }
                }
            }
        }
    )
}

private fun suggestedXmpName(label: String): String {
    val stem = label.map { if (it in "\\/:*?\"<>|") '_' else it }.joinToString("")
        .take(80).dropLastWhile { Character.isHighSurrogate(it) }.trim { it.isWhitespace() || it == '.' }
    return stem.ifBlank { "Photo metadata" } + ".xmp"
}
