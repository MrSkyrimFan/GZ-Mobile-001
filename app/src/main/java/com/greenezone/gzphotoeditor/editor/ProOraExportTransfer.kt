package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

internal data class ProOraExportStage(
    val id: String, val bytes: Long, val sha256: String,
    val format: ProLayeredFormat = ProLayeredFormat.OPEN_RASTER
) {
    init {
        require(UUID.fromString(id).toString() == id && bytes in 1..format.maxBytes &&
            NativeWorkFiles.validSha(sha256))
    }
}

internal data class ProOraPreparedExport(
    val stage: ProOraExportStage,
    val primary: ProDocument,
    val reset: ProDocument,
    val protectedSourceUris: Set<String>,
    val notes: List<ProOraRecordNote>
) {
    val format: ProLayeredFormat get() = stage.format

    fun encode(): String {
        val json = JSONObject().put("version", if (format == ProLayeredFormat.OPEN_RASTER) 1 else 2)
            .put("stage", stage.id).put("bytes", stage.bytes).put("sha256", stage.sha256)
            .put("project", String(ProStore.encodeProject(primary, reset), Charsets.UTF_8))
            .put("sources", org.json.JSONArray(protectedSourceUris.sorted()))
        if (format != ProLayeredFormat.OPEN_RASTER) json.put("format", format.name)
        return json.toString()
    }

    companion object {
        const val MIME = "image/openraster"
        private const val MAX_SOURCES = ProMath.MAX_LAYERS * 130

        fun decode(pending: PendingExport): ProOraPreparedExport? {
            if (pending.workspace != ExportWorkspace.PRO) return null
            val format = ProLayeredFormat.fromMime(pending.mime) ?: return null
            return try {
                val json = JSONObject(pending.recipe)
                if (format == ProLayeredFormat.OPEN_RASTER) {
                    if (json.getInt("version") != 1) return null
                } else if (json.getInt("version") != 2 || json.getString("format") != format.name) return null
                val stage = ProOraExportStage(json.getString("stage"), json.getLong("bytes"), json.getString("sha256"), format)
                val project = ProStore.decodeProject(json.getString("project")) ?: return null
                val rows = json.getJSONArray("sources")
                if (rows.length() > MAX_SOURCES) return null
                val sources = (0 until rows.length()).map { rows.getString(it) }.toSet()
                if (sources.size != rows.length() || sources.any { it.length !in 1..4096 || !it.startsWith("content://") }) {
                    return null
                }
                val needed = (project.document.layers + project.resetDocument.layers)
                    .filter { it.kind == ProLayerKind.IMAGE }.map { it.uri }.toSet()
                if (!sources.containsAll(needed)) return null
                ProOraPreparedExport(stage, project.document, project.resetDocument, sources, emptyList())
            } catch (_: Exception) { null }
        }
    }
}

/** A checked immutable archive is retained independently of each SAF destination attempt. */
internal class ProOraExportTransfer(private val context: Context) {
    // Keep the original OpenRaster storage identity for pending archives created by older builds.
    private val root = File(context.filesDir, "ora-exports-v1")
    private val reviewOwner = Any()
    private var attached = true

    /** A live review has an in-process lease. A persisted journal owns its stage across processes. */
    fun reconcile(journal: PendingExportJournal) {
        journal.reconcileLayeredProStages { current ->
            val retained = if (current == null) null else {
                val format = ProLayeredFormat.fromMime(current.mime)
                if (format != null) {
                    val request = ProOraPreparedExport.decode(current) ?: return@reconcileLayeredProStages
                    stageFile(request.stage.id, format)
                } else {
                    if (PendingProExportRecipe.decode(current) == null) return@reconcileLayeredProStages
                    null
                }
            }
            synchronized(lock) {
                root.listFiles()?.forEach { candidate ->
                    if (candidate != retained && candidate !in liveStages && removableStage(candidate) &&
                        NativeWorkFiles.regular(candidate)) candidate.delete()
                }
            }
        }
    }

    fun releaseReview(stage: ProOraExportStage) {
        synchronized(lock) {
            val file = stageFile(stage.id, stage.format)
            if (liveStages[file] === reviewOwner) liveStages.remove(file)
        }
    }

    fun releaseReviewsOnDispose() {
        synchronized(lock) {
            attached = false
            liveStages.entries.removeAll { (file, owner) -> owner === reviewOwner && isLayeredStage(file) }
        }
    }

    fun prepare(
        document: ProDocument, reset: ProDocument, originalUris: Set<String>, name: String,
        selectedId: String?, format: ProLayeredFormat = ProLayeredFormat.OPEN_RASTER, checkActive: () -> Unit
    ): ProOraPreparedExport = prepareArchive(
        document, reset, originalUris, name, selectedId, format, checkActive, continuation = null
    )

    fun prepareLinkedContinuation(
        document: ProDocument,
        reset: ProDocument,
        originalUris: Set<String>,
        name: String,
        continuation: LinkedProProjectFile.ContinuationExport,
        checkActive: () -> Unit
    ): ProOraPreparedExport = prepareArchive(
        document, reset, originalUris, name, continuation.selection,
        ProLayeredFormat.LINKED_PRO, checkActive, continuation
    )

    private fun prepareArchive(
        document: ProDocument,
        reset: ProDocument,
        originalUris: Set<String>,
        name: String,
        selectedId: String?,
        format: ProLayeredFormat,
        checkActive: () -> Unit,
        continuation: LinkedProProjectFile.ContinuationExport?
    ): ProOraPreparedExport {
        checkActive()
        val id = UUID.randomUUID().toString()
        val output = stageFile(id, format)
        val partial = synchronized(lock) {
            if (!attached) throw java.util.concurrent.CancellationException("The Pro workspace was closed.")
            NativeWorkFiles.mkdir(root)
            File.createTempFile("prepare-", ".tmp", root).also { liveStages[it] = reviewOwner }
        }
        var moved = false
        var accepted = false
        try {
            val notes = FileOutputStream(partial).use { stream ->
                val review = if (continuation == null) {
                    format.writeStage(context, document, reset, name, selectedId, stream, checkActive)
                } else {
                    continuation.write(context, stream, checkActive)
                    emptyList()
                }
                stream.fd.sync()
                review
            }
            val stage = ProOraExportStage(id, partial.length(),
                NativeWorkFiles.digest(partial, format.maxBytes), format)
            partial.inputStream().buffered().use { input ->
                if (continuation == null) format.verifyStage(context, input, checkActive)
                else if (LinkedProProjectFile.readArchive(context, input, checkActive) !is LinkedProProjectFile.Continuation)
                    throw IOException("The retained linked continuation could not be verified.")
            }
            checkActive()
            synchronized(lock) {
                if (!attached) throw java.util.concurrent.CancellationException("The Pro workspace was closed.")
                val occupied = requireNotNull(root.listFiles())
                    .filter { isLayeredStage(it) && NativeWorkFiles.regular(it) }.sumOf(File::length)
                if (occupied > MAX_STAGE_BYTES - stage.bytes || output.exists()) {
                    throw IOException("There is not enough room to retain the ${format.label} export.")
                }
                Files.move(partial.toPath(), output.toPath(), StandardCopyOption.ATOMIC_MOVE)
                moved = true
                liveStages[output] = reviewOwner
                NativeWorkFiles.syncDirectory(root)
            }
            verify(stage)
            val result = ProOraPreparedExport(stage, document, reset, originalUris, notes)
            accepted = true
            return result
        } finally {
            synchronized(lock) {
                liveStages.remove(partial)
                partial.delete()
                if (moved && !accepted) {
                    liveStages.remove(output)
                    output.delete()
                }
            }
        }
    }

    fun verify(stage: ProOraExportStage): File {
        val file = stageFile(stage.id, stage.format)
        if (!NativeWorkFiles.regular(file) || file.length() != stage.bytes ||
            NativeWorkFiles.digest(file, stage.format.maxBytes) != stage.sha256) {
            throw IOException("The retained ${stage.format.label} ${stage.format.outputNoun} could not be verified.")
        }
        return file
    }

    fun copy(
        request: ProOraPreparedExport, destination: Uri, onCopying: () -> Unit, checkActive: () -> Unit
    ) {
        val resolver = context.contentResolver
        if (destination.scheme != "content" || destination.authority == context.packageName + ".nativework") {
            throw IOException("Export cannot overwrite an original image.")
        }
        val target = equivalentUris(destination)
        val targetDocuments = target.mapNotNullTo(mutableSetOf(), ::documentKey)
        for (source in request.protectedSourceUris) {
            checkActive()
            val original = equivalentUris(Uri.parse(source))
            if (original.any { it in target || documentKey(it)?.let(targetDocuments::contains) == true }) {
                throw IOException("Export cannot overwrite an original image.")
            }
        }
        val format = request.format
        if (format.isNativePortable) {
            val file = verify(request.stage)
            val protected = request.protectedSourceUris.map(Uri::parse)
            VerifiedNewDocument.write(context, destination, "${format.label} ${format.outputNoun}", request.stage.bytes,
                request.stage.sha256, file::inputStream, checkActive, protected, onWriting = onCopying)
            return
        }
        val type = runCatching { resolver.getType(destination) }.getOrNull()
        if (type != null && type.startsWith("image/") && !format.acceptsDestinationMime(type)) {
            val destinationLabel = if (format == ProLayeredFormat.OPEN_RASTER) "an OpenRaster" else "a PSD"
            throw IOException("Choose $destinationLabel destination to keep the existing image safe.")
        }
        val file = verify(request.stage)
        checkActive()
        onCopying()
        resolver.openOutputStream(destination, "wt").let { opened ->
            if (opened == null) throw IOException("Could not write the chosen ${format.label} document.")
            opened.buffered().use { out ->
                file.inputStream().buffered().use { input -> copyArchive(input, out, format, checkActive) }
            }
        }
        checkActive()
        val digest = MessageDigest.getInstance("SHA-256")
        val input = resolver.openInputStream(destination)
            ?: throw IOException("Could not verify the chosen ${format.label} document.")
        val count = input.buffered().use { copyArchive(it, null, format, checkActive, digest) }
        if (count != request.stage.bytes ||
            digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } != request.stage.sha256) {
            throw IOException("The written ${format.label} document did not match the verified ${format.outputNoun}.")
        }
    }

    fun discard(stage: ProOraExportStage) {
        synchronized(lock) {
            val file = stageFile(stage.id, stage.format)
            liveStages.remove(file)
            if (NativeWorkFiles.regular(file)) file.delete()
        }
    }

    private fun stageFile(id: String, format: ProLayeredFormat) = File(root, "$id.${format.extension}")

    private fun isLayeredStage(file: File): Boolean = ProLayeredFormat.entries.any { it.extension == file.extension }

    private fun removableStage(candidate: File): Boolean {
        if (temporaryName.matches(candidate.name)) return true
        if (!isLayeredStage(candidate)) return false
        val id = candidate.nameWithoutExtension
        return runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)
    }

    private fun documentKey(uri: Uri): Pair<String, String>? {
        val authority = uri.authority ?: return null
        val document = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
        return authority to document
    }

    private fun equivalentUris(uri: Uri): Set<Uri> {
        val resolver = context.contentResolver
        val result = linkedSetOf(uri)
        fun add(candidate: Uri?) {
            if (candidate != null && candidate.scheme == "content") result += candidate
        }
        add(runCatching { resolver.canonicalize(uri) }.getOrNull())
        for (candidate in result.toList()) {
            val equivalent = runCatching {
                if (candidate.authority == MediaStore.AUTHORITY) MediaStore.getDocumentUri(context, candidate)
                else if (documentKey(candidate) != null) MediaStore.getMediaUri(context, candidate)
                else null
            }.getOrNull()
            add(equivalent)
        }
        for (candidate in result.toList()) add(runCatching { resolver.canonicalize(candidate) }.getOrNull())
        return result
    }

    private fun copyArchive(
        input: java.io.InputStream, output: java.io.OutputStream?, format: ProLayeredFormat,
        checkActive: () -> Unit, digest: MessageDigest? = null
    ): Long {
        val bytes = ByteArray(64 * 1024)
        var count = 0L
        while (true) {
            checkActive()
            val size = input.read(bytes)
            if (size < 0) return count
            if (size == 0) throw IOException("The archive read made no progress.")
            count += size
            if (count > format.maxBytes) throw IOException("The ${format.label} ${format.outputNoun} exceeds its byte limit.")
            output?.write(bytes, 0, size)
            digest?.update(bytes, 0, size)
        }
    }

    private companion object {
        private const val MAX_STAGE_BYTES = 128L * 1024 * 1024
        private val lock = Any()
        private val liveStages = mutableMapOf<File, Any>()
        private val temporaryName = Regex("prepare-[0-9]{1,24}\\.tmp")
    }
}
