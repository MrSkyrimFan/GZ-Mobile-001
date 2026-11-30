package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Formats with independently editable raster layers and a verified provider transfer. */
internal enum class ProLayeredFormat(
    val label: String,
    val extension: String,
    val mime: String,
    val outputNoun: String,
    val maxBytes: Long,
    private val alternativeTypes: List<String>
) {
    OPEN_RASTER("OpenRaster", "ora", ProOraPreparedExport.MIME, "archive",
        ProOraLimits.MAX_ARCHIVE_BYTES, listOf("application/octet-stream", "application/zip")),
    PSD("PSD", "psd", ProPsdCodec.MIME, "document", ProPsdLimits.MAX_FILE_BYTES.toLong(),
        listOf("image/x-photoshop", "image/psd", "application/x-photoshop", "application/octet-stream")),
    EMBEDDED_PRO("Pro project", "gzpropack", EmbeddedProProjectFile.MIME, "package",
        EmbeddedProProjectFile.MAX_BYTES, listOf("application/octet-stream")),
    LINKED_PRO("Linked Pro project", "gzprolink", LinkedProProjectFile.MIME, "file",
        EmbeddedProProjectFile.MAX_LINKED_BYTES, listOf("application/octet-stream"));

    val isNativePortable: Boolean get() = this == EMBEDDED_PRO || this == LINKED_PRO

    val pickerTypes: Array<String> get() = (listOf(mime) + alternativeTypes).toTypedArray()
    val filename: String get() = "GZEditorPro_Pro.$extension"

    fun acceptsDestinationMime(type: String): Boolean = type == mime || type in alternativeTypes

    fun open(context: Context, uri: Uri, input: InputStream, checkActive: () -> Unit): ProLayeredOpened {
        if (this == EMBEDDED_PRO) {
            val opened = EmbeddedProProjectFile.open(context, input, checkActive).use { it.publish(checkActive) }
            return ProLayeredOpened(opened.project.document, opened.project.resetDocument,
                opened.selectedLayerId, emptyList(), opened::discardUnadopted,
                opened::prepareAdoption, opened::adopted)
        }
        val plan = prepareImport(context, uri, input, checkActive)
        val staged = ProOraSourceStore(context).stage(plan.assets, checkActive)
        try {
            val document = plan.materialize(context, staged.uris, checkActive)
            return ProLayeredOpened(document, document, plan.selectedLayerId, plan.notes, staged::discardUnadopted)
        } catch (failure: Throwable) {
            staged.discardUnadopted()
            throw failure
        }
    }

    private fun prepareImport(
        context: Context, uri: Uri, input: InputStream, checkActive: () -> Unit
    ): ProLayeredImportPlan = when (this) {
        OPEN_RASTER -> {
            val plan = ProOraInterop.prepareImport(ProOraArchive.read(input, checkActive), checkActive)
            ProLayeredImportPlan(plan.assets, plan.selectedLayerId, plan.notes, plan::materialize)
        }
        PSD -> {
            val plan = ProPsdNativeBridge.prepareImport(
                ProPsdCodec.read(input, checkActive), displayName(context, uri), checkActive
            )
            ProLayeredImportPlan(plan.assets, plan.selectedLayerId, plan.review, plan::materialize)
        }
        EMBEDDED_PRO -> throw IOException("This package requires its exact native originals.")
        LINKED_PRO -> throw IOException("Choose the original photos before opening the linked Pro project.")
    }

    fun writeStage(
        context: Context, document: ProDocument, reset: ProDocument, name: String, selectedId: String?,
        output: OutputStream, checkActive: () -> Unit
    ): List<ProOraRecordNote> = when (this) {
        OPEN_RASTER -> {
            val archive = ProOraInterop.prepareExport(context, document, name, selectedId, checkActive)
            ProOraArchive.write(archive, output, checkActive)
            archive.notes
        }
        PSD -> {
            val artifact = ProPsdNativeBridge.prepareExport(context, document, name, selectedId, checkActive)
            ProPsdCodec.write(artifact.document, output, checkActive)
            artifact.review
        }
        EMBEDDED_PRO -> {
            EmbeddedProProjectFile.write(context, ProStore.SavedProject(document, reset), selectedId, output, checkActive)
            emptyList()
        }
        LINKED_PRO -> {
            LinkedProProjectFile.write(context, ProStore.SavedProject(document, reset), selectedId, output, checkActive)
            emptyList()
        }
    }

    fun verifyStage(context: Context, input: InputStream, checkActive: () -> Unit) {
        when (this) {
            OPEN_RASTER -> ProOraArchive.read(input, checkActive)
            PSD -> ProPsdCodec.read(input, checkActive)
            EMBEDDED_PRO -> EmbeddedProProjectFile.verify(context, input, checkActive)
            LINKED_PRO -> LinkedProProjectFile.read(context, input, checkActive)
        }
    }

    companion object {
        fun fromMime(mime: String): ProLayeredFormat? = entries.firstOrNull { it.mime == mime }
    }
}

internal class ProLayeredOpened(
    val document: ProDocument,
    val reset: ProDocument,
    val selectedLayerId: String?,
    val notes: List<ProOraRecordNote>,
    private val cleanupSources: () -> Unit,
    private val prepareSources: () -> Unit = {},
    private val acceptSources: () -> Unit = {}
) {
    fun prepareAdoption() = prepareSources()
    fun adopted() = acceptSources()
    fun discardUnadopted() = cleanupSources()
}

private class ProLayeredImportPlan(
    val assets: List<ProOraImportAsset>,
    val selectedLayerId: String?,
    val notes: List<ProOraRecordNote>,
    private val create: (Context, Map<String, Uri>, () -> Unit) -> ProDocument
) {
    fun materialize(context: Context, sources: Map<String, Uri>, checkActive: () -> Unit): ProDocument =
        create(context, sources, checkActive)
}

private fun displayName(context: Context, uri: Uri): String = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { row ->
        if (row.moveToFirst() && !row.isNull(0)) row.getString(0) else null
    }
}.getOrNull()?.substringBeforeLast('.')?.filter { it.code >= 32 && it.code != 127 }?.trim()?.take(120)
    ?.takeIf { it.isNotBlank() } ?: "Photoshop document"
