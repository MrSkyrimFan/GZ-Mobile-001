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

internal data class ProOraExportStage(val id: String, val bytes: Long, val sha256: String) {
    init {
        require(UUID.fromString(id).toString() == id && bytes in 1..ProOraLimits.MAX_ARCHIVE_BYTES &&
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
    fun encode(): String = JSONObject().put("version", 1)
        .put("stage", stage.id).put("bytes", stage.bytes).put("sha256", stage.sha256)
        .put("project", String(ProStore.encodeProject(primary, reset), Charsets.UTF_8))
        .put("sources", org.json.JSONArray(protectedSourceUris.sorted())).toString()

    companion object {
        const val MIME = "image/openraster"
        private const val MAX_SOURCES = ProMath.MAX_LAYERS * 130

        fun decode(pending: PendingExport): ProOraPreparedExport? {
            if (pending.workspace != ExportWorkspace.PRO || pending.mime != MIME) return null
            return try {
                val json = JSONObject(pending.recipe)
                if (json.getInt("version") != 1) return null
                val stage = ProOraExportStage(json.getString("stage"), json.getLong("bytes"), json.getString("sha256"))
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
    private val root = File(context.filesDir, "ora-exports-v1")
    private val reviewOwner = Any()
    private var attached = true

    /** A live review has an in-process lease. A persisted journal owns its stage across processes. */
    fun reconcile(journal: PendingExportJournal) {
        journal.reconcileProOraStages { current ->
            val retained = if (current != null && current.mime == ProOraPreparedExport.MIME) {
                val request = ProOraPreparedExport.decode(current) ?: return@reconcileProOraStages
                stageFile(request.stage.id)
            } else null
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
            val file = stageFile(stage.id)
            if (liveStages[file] === reviewOwner) liveStages.remove(file)
        }
    }

    fun releaseReviewsOnDispose() {
        synchronized(lock) {
            attached = false
            liveStages.entries.removeAll { (file, owner) -> owner === reviewOwner && file.name.endsWith(".ora") }
        }
    }

    fun prepare(
        document: ProDocument, reset: ProDocument, originalUris: Set<String>, name: String,
        selectedId: String?, checkActive: () -> Unit
    ): ProOraPreparedExport {
        val packageData = ProOraInterop.prepareExport(context, document, name, selectedId, checkActive)
        checkActive()
        val id = UUID.randomUUID().toString()
        val output = stageFile(id)
        val partial = synchronized(lock) {
            if (!attached) throw java.util.concurrent.CancellationException("The OpenRaster workspace was closed.")
            NativeWorkFiles.mkdir(root)
            File.createTempFile("prepare-", ".tmp", root).also { liveStages[it] = reviewOwner }
        }
        var moved = false
        var accepted = false
        try {
            FileOutputStream(partial).use { stream ->
                ProOraArchive.write(packageData, stream, checkActive)
                stream.fd.sync()
            }
            val stage = ProOraExportStage(id, partial.length(),
                NativeWorkFiles.digest(partial, ProOraLimits.MAX_ARCHIVE_BYTES))
            partial.inputStream().buffered().use { ProOraArchive.read(it, checkActive) }
            checkActive()
            synchronized(lock) {
                if (!attached) throw java.util.concurrent.CancellationException("The OpenRaster workspace was closed.")
                val occupied = requireNotNull(root.listFiles())
                    .filter { it.name.endsWith(".ora") && NativeWorkFiles.regular(it) }.sumOf(File::length)
                if (occupied > MAX_STAGE_BYTES - stage.bytes || output.exists()) {
                    throw IOException("There is not enough room to retain the OpenRaster export.")
                }
                Files.move(partial.toPath(), output.toPath(), StandardCopyOption.ATOMIC_MOVE)
                moved = true
                liveStages[output] = reviewOwner
                NativeWorkFiles.syncDirectory(root)
            }
            verify(stage)
            val result = ProOraPreparedExport(stage, document, reset, originalUris, packageData.notes)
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
        val file = stageFile(stage.id)
        if (!NativeWorkFiles.regular(file) || file.length() != stage.bytes ||
            NativeWorkFiles.digest(file, ProOraLimits.MAX_ARCHIVE_BYTES) != stage.sha256) {
            throw IOException("The retained OpenRaster archive could not be verified.")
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
        val type = runCatching { resolver.getType(destination) }.getOrNull()
        if (type != null && type.startsWith("image/") && type != ProOraPreparedExport.MIME) {
            throw IOException("Choose an OpenRaster destination to keep the existing image safe.")
        }
        val file = verify(request.stage)
        checkActive()
        onCopying()
        resolver.openOutputStream(destination, "wt").let { opened ->
            if (opened == null) throw IOException("Could not write the chosen OpenRaster document.")
            opened.buffered().use { out ->
                file.inputStream().buffered().use { input -> copyArchive(input, out, checkActive) }
            }
        }
        checkActive()
        val digest = MessageDigest.getInstance("SHA-256")
        val input = resolver.openInputStream(destination)
            ?: throw IOException("Could not verify the chosen OpenRaster document.")
        val count = input.buffered().use { copyArchive(it, null, checkActive, digest) }
        if (count != request.stage.bytes ||
            digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } != request.stage.sha256) {
            throw IOException("The written OpenRaster document did not match the verified archive.")
        }
    }

    fun discard(stage: ProOraExportStage) {
        synchronized(lock) {
            val file = stageFile(stage.id)
            liveStages.remove(file)
            if (NativeWorkFiles.regular(file)) file.delete()
        }
    }

    private fun stageFile(id: String) = File(root, "$id.ora")

    private fun removableStage(candidate: File): Boolean {
        val name = candidate.name
        if (temporaryName.matches(name)) return true
        if (!name.endsWith(".ora")) return false
        val id = name.removeSuffix(".ora")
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
        input: java.io.InputStream, output: java.io.OutputStream?, checkActive: () -> Unit,
        digest: MessageDigest? = null
    ): Long {
        val bytes = ByteArray(64 * 1024)
        var count = 0L
        while (true) {
            checkActive()
            val size = input.read(bytes)
            if (size < 0) return count
            if (size == 0) throw IOException("The archive read made no progress.")
            count += size
            if (count > ProOraLimits.MAX_ARCHIVE_BYTES) throw IOException("The OpenRaster archive exceeds its byte limit.")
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
