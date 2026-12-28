package com.greenezone.gzphotoeditor.editor

import android.net.Uri
import androidx.core.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID

internal enum class ExportWorkspace { PHOTO, COLLAGE, PRO, GIF;
    val retainsStageAcrossPickerAttempts get() = this == COLLAGE || this == GIF
}

internal enum class PendingExportPhase {
    PICKING, PREPARING, COPYING, RETRY, DESTINATION_UNCERTAIN
}

internal data class PendingExport(
    val workspace: ExportWorkspace,
    val id: String,
    val phase: PendingExportPhase,
    val mime: String,
    val filename: String,
    val recipe: String,
    val destination: String? = null,
    val nativeOwnerId: String? = null,
    val restoreNativeDraft: Boolean = true,
    val stageId: String? = null,
    val uncertainDestinations: List<String> = emptyList(),
    val reviewGifBeforeSaving: Boolean = false
) {
    val stageKey: String get() = stageId ?: id
}

/** One immutable recipe per workspace. Only the matching picker can claim its result. */
internal class PendingExportJournal(
    filesDirectory: File,
    private val verifyNativeResolution: (File, ByteArray, Long) -> Unit = NamedProjectIdentity::verify
) {
    private val directory = File(filesDirectory, "pending-exports")

    private fun file(workspace: ExportWorkspace) =
        AtomicFile(File(directory, workspace.name + ".json"))

    /** Root routing only needs the newest intact header, not every stored recipe. */
    fun latestWorkspace(): ExportWorkspace? = synchronized(lock) {
        ExportWorkspace.entries.mapNotNull { workspace ->
            val atomic = file(workspace)
            val base = atomic.baseFile
            if (!recoverRetainedPublication(workspace, base)) return@mapNotNull null
            val backup = File(base.path + ".bak")
            val authoritative = if (backup.isFile) backup else base
            if (!authoritative.isFile || authoritative.length() !in 1L..MAX_RECORD_BYTES) {
                return@mapNotNull null
            }
            val modified = authoritative.lastModified()
            val header = try {
                atomic.openRead().use { input ->
                    val bytes = ByteArray(192)
                    var offset = 0
                    while (offset < bytes.size) {
                        val count = input.read(bytes, offset, bytes.size - offset)
                        if (count <= 0) break
                        offset += count
                    }
                    String(bytes, 0, offset, Charsets.UTF_8)
                }
            } catch (_: IOException) { return@mapNotNull null }
            val match = HEADER.find(header) ?: return@mapNotNull null
            val (_, storedWorkspace, id, phase) = match.groupValues
            if (storedWorkspace != workspace.name || !isCanonicalId(id) ||
                PendingExportPhase.entries.none { it.name == phase }) return@mapNotNull null
            workspace to modified
        }.maxByOrNull { it.second }?.first
    }

    fun read(workspace: ExportWorkspace): PendingExport? = synchronized(lock) {
        val file = file(workspace)
        if (!recoverRetainedPublication(workspace, file.baseFile)) return@synchronized null
        val source = try {
            file.openRead()
        } catch (_: IOException) { return@synchronized null }
        try {
            val data = source.use { input ->
                if (input.channel.size() > MAX_RECORD_BYTES) return@synchronized null
                input.readBytes()
            }
            val json = JSONObject(String(data, Charsets.UTF_8))
            if (json.getInt("version") != 1 || json.getString("workspace") != workspace.name) {
                return@synchronized null
            }
            val id = json.getString("id")
            if (!isCanonicalId(id)) return@synchronized null
            val stageId = if (json.has("stageId")) {
                json.getString("stageId").takeIf { workspace.retainsStageAcrossPickerAttempts && isCanonicalId(it) }
                    ?: return@synchronized null
            } else null
            val uncertainDestinations = if (json.has("uncertainDestinations")) {
                if (!workspace.retainsStageAcrossPickerAttempts) return@synchronized null
                val values = json.getJSONArray("uncertainDestinations")
                List(values.length()) { index ->
                    values.getString(index).also { value ->
                        if (!isProviderDestination(Uri.parse(value))) {
                            return@synchronized null
                        }
                    }
                }.distinct()
            } else emptyList()
            val reviewGifBeforeSaving = json.optBoolean("reviewGifBeforeSaving")
            if (reviewGifBeforeSaving && workspace != ExportWorkspace.GIF) return@synchronized null
            PendingExport(
                workspace, id, PendingExportPhase.valueOf(json.getString("phase")),
                json.getString("mime"), json.getString("filename"), json.getString("recipe"),
                json.optString("destination").takeIf { it.isNotEmpty() },
                json.optString("nativeOwnerId").takeIf { it.isNotEmpty() },
                json.optBoolean("restoreNativeDraft", true) && !nativeIsResolved(workspace, id),
                stageId,
                uncertainDestinations,
                reviewGifBeforeSaving
            )
        } catch (_: Exception) { null }
    }

    fun begin(workspace: ExportWorkspace, mime: String, filename: String, recipe: String,
        nativeOwnerId: String? = null, reviewGifBeforeSaving: Boolean = false): PendingExport =
        synchronized(lock) {
            require(!reviewGifBeforeSaving || workspace == ExportWorkspace.GIF)
            check(read(workspace) == null) { "Finish or discard the previous export request first" }
            write(newRecord(workspace, mime, filename, recipe).copy(
                nativeOwnerId = nativeOwnerId, reviewGifBeforeSaving = reviewGifBeforeSaving
            ))
        }

    // Only a PHOTO recovery prompt requires the exact effective snapshot it displayed.
    // The writer must still be able to retire its PREPARING claim after entering COPYING.
    fun retryPhotoRecovery(expected: PendingExport): PendingExport? = synchronized(lock) {
        if (expected.workspace != ExportWorkspace.PHOTO) return@synchronized null
        val current = read(ExportWorkspace.PHOTO)?.takeIf { it == expected } ?: return@synchronized null
        val next = write(newRecord(current.workspace, current.mime, current.filename, current.recipe).copy(
            nativeOwnerId = current.nativeOwnerId ?: current.id,
            restoreNativeDraft = current.restoreNativeDraft
        ))
        clearNativeResolution(current.workspace, current.id)
        next
    }

    fun discardPhotoRecovery(expected: PendingExport): Boolean = synchronized(lock) {
        if (expected.workspace != ExportWorkspace.PHOTO || read(ExportWorkspace.PHOTO) != expected) {
            return@synchronized false
        }
        file(ExportWorkspace.PHOTO).delete()
        requirePhotoRecoveryAbsent()
        clearNativeResolution(ExportWorkspace.PHOTO, expected.id)
        true
    }

    // Only a confirmed absence can retire a stale prompt. An unreadable file still has custody.
    fun readPhotoRecovery(): PendingExport? = synchronized(lock) {
        read(ExportWorkspace.PHOTO) ?: run {
            requirePhotoRecoveryAbsent()
            null
        }
    }

    private fun requirePhotoRecoveryAbsent() {
        val base = file(ExportWorkspace.PHOTO).baseFile
        val absent = listOf(base, File(base.path + ".bak"), File(base.path + ".new")).all {
            Files.notExists(it.toPath(), LinkOption.NOFOLLOW_LINKS)
        }
        if (!absent || NamedProjectIdentity.hasPendingPublication(base)) {
            throw IOException("Could not confirm the export request was cleared.")
        }
    }

    fun retry(prior: PendingExport): PendingExport = synchronized(lock) {
        val current = matching(prior) ?: throw IOException("Export request is no longer available")
        val retainsStage = current.workspace.retainsStageAcrossPickerAttempts
        val priorDestination = current.destination?.takeIf {
            isProviderDestination(Uri.parse(it)) &&
                (current.phase == PendingExportPhase.COPYING || current.phase == PendingExportPhase.DESTINATION_UNCERTAIN)
        }
        val next = write(newRecord(current.workspace, current.mime, current.filename, current.recipe).copy(
            nativeOwnerId = current.nativeOwnerId ?: current.id,
            restoreNativeDraft = current.restoreNativeDraft,
            stageId = current.stageKey.takeIf { retainsStage },
            uncertainDestinations = if (retainsStage) {
                (current.uncertainDestinations + listOfNotNull(priorDestination)).distinct()
            } else emptyList(),
            reviewGifBeforeSaving = current.reviewGifBeforeSaving
        ), verifyRetainedPublication = retainsStage)
        clearNativeResolution(current.workspace, current.id)
        next
    }

    /** An unreadable journal cannot authorize deleting any completed stage. */
    fun reconcileGifStages(cleanup: (PendingExport?) -> Unit) = reconcileStages(ExportWorkspace.GIF, cleanup)

    fun reconcileCollageStages(cleanup: (PendingExport?) -> Unit) = reconcileStages(ExportWorkspace.COLLAGE, cleanup)

    fun reconcileLayeredProStages(cleanup: (PendingExport?) -> Unit) = reconcileStages(ExportWorkspace.PRO, cleanup)

    private fun reconcileStages(workspace: ExportWorkspace, cleanup: (PendingExport?) -> Unit) = synchronized(lock) {
        val current = read(workspace)
        val base = file(workspace).baseFile
        val unresolved = base.exists() || File(base.path + ".bak").exists() ||
            File(base.path + ".new").exists() || NamedProjectIdentity.hasPendingPublication(base)
        if (current != null || !unresolved) cleanup(current)
    }

    /** Serialize a completed stage publication with advancement of its picker attempt. */
    fun publishGifStage(expected: PendingExport, publish: () -> Unit) =
        publishStage(expected, ExportWorkspace.GIF, publish)

    fun publishCollageStage(expected: PendingExport, publish: () -> Unit) =
        publishStage(expected, ExportWorkspace.COLLAGE, publish)

    private fun publishStage(expected: PendingExport, workspace: ExportWorkspace, publish: () -> Unit) = synchronized(lock) {
        val current = matching(expected)
        val mayPrepare = current?.phase == PendingExportPhase.PREPARING ||
            workspace == ExportWorkspace.GIF && current?.phase == PendingExportPhase.PICKING
        if (current == null || current.workspace != workspace || current.stageKey != expected.stageKey || !mayPrepare) {
            throw IOException("The export request changed while preparing its file.")
        }
        publish()
    }

    private fun recoverRetainedPublication(workspace: ExportWorkspace, base: File): Boolean {
        if (!workspace.retainsStageAcrossPickerAttempts || !NamedProjectIdentity.hasPendingPublication(base)) return true
        return try {
            NamedProjectIdentity.recoverPublication(base, MAX_RECORD_BYTES)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun confirmGifPreview(expected: PendingExport): PendingExport? = synchronized(lock) {
        val current = matching(expected)?.takeIf {
            it.workspace == ExportWorkspace.GIF && it.phase == PendingExportPhase.PICKING &&
                it.reviewGifBeforeSaving && it.stageKey == expected.stageKey &&
                it.nativeOwnerId == expected.nativeOwnerId
        } ?: return@synchronized null
        write(current.copy(reviewGifBeforeSaving = false), verifyRetainedPublication = true)
    }

    /** A stopped private preview retains its recipe but is no longer eligible to restart automatically. */
    fun pauseGifPreview(expected: PendingExport): PendingExport? = synchronized(lock) {
        val current = matching(expected)?.takeIf {
            it.workspace == ExportWorkspace.GIF &&
                (it.phase == PendingExportPhase.PICKING || it.phase == PendingExportPhase.RETRY) &&
                it.reviewGifBeforeSaving && it.destination == null && it.stageKey == expected.stageKey &&
                it.recipe == expected.recipe && it.nativeOwnerId == expected.nativeOwnerId
        } ?: return@synchronized null
        if (current.phase == PendingExportPhase.RETRY) return@synchronized current
        write(current.copy(phase = PendingExportPhase.RETRY), verifyRetainedPublication = true)
    }

    fun claim(expected: PendingExport, destination: Uri): PendingExport? = synchronized(lock) {
        val current = matching(expected)?.takeIf {
            it.phase == PendingExportPhase.PICKING && !it.reviewGifBeforeSaving
        }
            ?: return@synchronized null
        require(isProviderDestination(destination)) { "The picker returned an invalid export destination" }
        write(current.copy(phase = PendingExportPhase.PREPARING, destination = destination.toString()))
    }

    fun copying(expected: PendingExport) = synchronized(lock) {
        val current = matching(expected)?.takeIf { it.phase == PendingExportPhase.PREPARING }
            ?: throw IOException("Export request is no longer active")
        write(current.copy(phase = PendingExportPhase.COPYING))
    }

    fun failed(expected: PendingExport): PendingExport? = synchronized(lock) {
        val current = matching(expected) ?: return@synchronized null
        val phase = when (current.phase) {
            PendingExportPhase.COPYING, PendingExportPhase.DESTINATION_UNCERTAIN ->
                PendingExportPhase.DESTINATION_UNCERTAIN
            else -> PendingExportPhase.RETRY
        }
        write(current.copy(phase = phase))
    }

    fun cancelPicker(expected: PendingExport): Boolean = synchronized(lock) {
        if (matching(expected)?.phase != PendingExportPhase.PICKING) return@synchronized false
        discard(expected)
    }

    fun discard(expected: PendingExport): Boolean = synchronized(lock) {
        if (matching(expected) == null) return@synchronized false
        file(expected.workspace).delete()
        if (read(expected.workspace)?.id == expected.id) throw IOException("Export request could not be cleared")
        clearNativeResolution(expected.workspace, expected.id)
        true
    }

    private fun resolutionFile() = AtomicFile(File(directory, "native-resolutions.json"))

    private fun resolvedIds(): Map<ExportWorkspace, String> {
        val atomic = resolutionFile()
        NamedProjectIdentity.recoverPublication(atomic.baseFile, 2048)
        if (!atomic.baseFile.exists() && !File(atomic.baseFile.path + ".bak").exists()) return emptyMap()
        return atomic.openRead().use { input ->
            if (input.channel.size() !in 2L..2048L) throw IOException("Invalid native-resolution record")
            val json = JSONObject(String(input.readBytes(), Charsets.UTF_8))
            ExportWorkspace.entries.mapNotNull { workspace ->
                val id = json.optString(workspace.name)
                if (id.isEmpty()) null else {
                    if (!isCanonicalId(id)) throw IOException("Invalid native-resolution identity")
                    workspace to id
                }
            }.toMap()
        }
    }

    private fun nativeIsResolved(workspace: ExportWorkspace, id: String): Boolean = try {
        resolvedIds()[workspace] == id
    } catch (_: Exception) {
        // An unreadable restoration permission cannot resurrect native edits;
        // the independent captured export record remains available for retry.
        true
    }

    private fun writeResolvedIds(ids: Map<ExportWorkspace, String>) {
        val bytes = JSONObject().apply {
            ids.forEach { (workspace, id) -> put(workspace.name, id) }
        }.toString().toByteArray(Charsets.UTF_8)
        check(bytes.size <= 2048)
        // Keep verified previous permissions recoverable until the new record
        // has passed readback. A failed disposition must not revoke restoration.
        NamedProjectIdentity.publish(resolutionFile().baseFile, bytes, 2048, verifyNativeResolution)
    }

    private fun clearNativeResolution(workspace: ExportWorkspace, id: String) {
        try {
            val ids = resolvedIds()
            if (ids[workspace] == id) writeResolvedIds(ids - workspace)
        } catch (_: Exception) {
            // The old request ID cannot match a newly created export.
        }
    }

    /**
     * Revoke native restoration without deleting captured export bytes or
     * uncertain-destination custody. Multiple owners share one small atomic
     * record so a Regular-to-Pro transaction does not half-resolve its parents.
     * Call only once all native targets are ready and before their live commit.
     */
    fun suppressNativeRestores(
        owners: List<Pair<ExportWorkspace, String>>
    ): List<PendingExport> = synchronized(lock) {
        if (owners.isEmpty()) return@synchronized emptyList()
        // Fail closed for restoration, but never report an unknown permission
        // state as a successfully recorded live disposition.
        val ids = resolvedIds().toMutableMap()
        val records = owners.mapNotNull { (workspace, ownerId) ->
            read(workspace)?.takeIf { (it.nativeOwnerId ?: it.id) == ownerId && it.restoreNativeDraft }
        }
        if (records.isEmpty()) return@synchronized emptyList()
        records.forEach { ids[it.workspace] = it.id }
        val resolved = records.map { it.copy(restoreNativeDraft = false) }
        writeResolvedIds(ids)
        resolved
    }

    fun suppressNativeRestore(expected: PendingExport, ownerId: String): PendingExport? = synchronized(lock) {
        val current = matching(expected) ?: return@synchronized null
        if ((current.nativeOwnerId ?: current.id) != ownerId) return@synchronized null
        resolvedIds() // Unknown storage state must reject the live departure.
        if (!current.restoreNativeDraft) return@synchronized current
        suppressNativeRestores(listOf(current.workspace to ownerId))
            .firstOrNull { it.id == current.id }
    }

    private fun matching(expected: PendingExport): PendingExport? =
        read(expected.workspace)?.takeIf { it.id == expected.id }

    private fun newRecord(workspace: ExportWorkspace, mime: String, filename: String, recipe: String) =
        PendingExport(workspace, UUID.randomUUID().toString(), PendingExportPhase.PICKING, mime, filename, recipe)

    private fun write(record: PendingExport, verifyRetainedPublication: Boolean = false): PendingExport {
        val bytes = JSONObject().apply {
            put("version", 1)
            put("workspace", record.workspace.name)
            put("id", record.id)
            put("phase", record.phase.name)
            put("mime", record.mime)
            put("filename", record.filename)
            put("recipe", record.recipe)
            if (record.destination != null) put("destination", record.destination)
            if (record.nativeOwnerId != null) put("nativeOwnerId", record.nativeOwnerId)
            put("restoreNativeDraft", record.restoreNativeDraft)
            if (record.stageId != null) put("stageId", record.stageId)
            if (record.reviewGifBeforeSaving) put("reviewGifBeforeSaving", true)
            if (record.uncertainDestinations.isNotEmpty()) {
                put("uncertainDestinations", JSONArray(record.uncertainDestinations))
            }
        }.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_RECORD_BYTES) throw IOException("Export recipe is too large to keep for recovery")
        val file = file(record.workspace)
        if (verifyRetainedPublication) {
            NamedProjectIdentity.publish(file.baseFile, bytes, MAX_RECORD_BYTES)
            return record
        }
        val output = file.startWrite()
        try {
            output.write(bytes)
            output.fd.sync()
            file.finishWrite(output)
        } catch (error: Throwable) {
            file.failWrite(output)
            throw error
        }
        // AtomicFile can log a failed publish without throwing. The picker must
        // never be launched until its exact recovery record can be read back.
        file.openRead().use { input ->
            val buffer = ByteArray(8_192)
            var offset = 0
            while (offset < bytes.size) {
                val count = input.read(buffer, 0, minOf(buffer.size, bytes.size - offset))
                if (count <= 0 || (0 until count).any { buffer[it] != bytes[offset + it] }) {
                    throw IOException("Export recovery record could not be verified")
                }
                offset += count
            }
            if (input.read() != -1) throw IOException("Export recovery record could not be verified")
        }
        return record
    }

    private companion object {
        val lock = Any()
        const val MAX_RECORD_BYTES = 12_000_000L
        // write() uses the stable insertion order of Android's JSONObject.
        val HEADER = Regex("""^\{"version":1,"workspace":"([A-Z]+)","id":"([0-9a-f-]{36})","phase":"([A-Z_]+)","mime":""")

        fun isProviderDestination(uri: Uri): Boolean =
            uri.scheme == "content" && !uri.authority.isNullOrEmpty()

        fun isCanonicalId(id: String): Boolean = try {
            UUID.fromString(id).toString() == id
        } catch (_: IllegalArgumentException) { false }
    }
}
