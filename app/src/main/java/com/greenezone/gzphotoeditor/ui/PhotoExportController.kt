package com.greenezone.gzphotoeditor.ui

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.result.ActivityResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditDocumentCodec
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportSizing
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.GeometryMath
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.ImageExportWriter
import com.greenezone.gzphotoeditor.editor.ImagePipeline
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.PhotoGeometry
import com.greenezone.gzphotoeditor.editor.PhotoGeometryPlan
import com.greenezone.gzphotoeditor.editor.RegularDevelopSource
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.SocialPreset
import com.greenezone.gzphotoeditor.editor.writeStagedImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException

private const val PRECISION_SCHEMA = "srgb-png16-v1"
private const val DNG_PRECISION_SCHEMA = "calibrated-dng-to-srgb-png16-v1"
private val precisionExportSettings = ExportSettings(
    format = ImageExportFormat.PNG,
    background = ExportBackground.TRANSPARENT
)

internal data class PhotoExportRequest(
    val source: Uri,
    val settings: ExportSettings,
    val edits: EditDocument,
    val precision: RegularPrecisionSource.Identity? = null,
    val precisionFormat: RegularPrecisionFormat = RegularPrecisionFormat.PNG16
) {
    init {
        require(precision != null || precisionFormat == RegularPrecisionFormat.PNG16)
        if (precision != null) {
            require(source.scheme == "content" && !source.authority.isNullOrEmpty()) {
                "A content source is required for 16-bit PNG export."
            }
            require(settings == precisionExportSettings) { "16-bit PNG export requires the original dimensions." }
            val exposure = edits.grade.exposure
            require(exposure.isFinite() && exposure in -2f..2f &&
                edits == EditDocument(grade = Grade(exposure = exposure))) {
                "16-bit PNG export currently supports only Exposure edits."
            }
        }
    }

    fun encode(): String {
        val photo = if (precision == null) JSONObject().apply {
            put("source", source.toString())
            put("edits", EditDocumentCodec.encodeBounded(edits))
        } else JSONObject().apply {
            put("precisionSchema", when (precisionFormat) {
                RegularPrecisionFormat.PNG16 -> PRECISION_SCHEMA
                RegularPrecisionFormat.DNG -> DNG_PRECISION_SCHEMA
            })
            put("precisionSource", JSONObject().apply {
                put("uri", source.toString())
                put("sha256", precision.sha256)
                put("bytes", precision.byteLength)
                put("width", precision.width)
                put("height", precision.height)
            })
            put("exposureBits", edits.grade.exposure.toRawBits())
        }
        return PendingImageRecipe(settings, photo.toString()).encode()
    }

    companion object {
        fun decode(pending: PendingExport): PhotoExportRequest? {
            if (pending.workspace != ExportWorkspace.PHOTO) return null
            val image = PendingImageRecipe.decode(pending.recipe) ?: return null
            if (image.settings.format.mime != pending.mime) return null
            return try {
                val photo = JSONObject(image.payload)
                if (photo.has("precisionSchema") || photo.has("precisionSource") || photo.has("exposureBits")) {
                    decodePrecision(photo, image.settings)?.takeIf { it.encode() == pending.recipe }
                } else {
                    val source = Uri.parse(photo.getString("source"))
                    val edits = EditDocumentCodec.decode(photo.getString("edits")) ?: return null
                    source.takeIf { it.scheme == "content" }?.let { PhotoExportRequest(it, image.settings, edits) }
                }
            } catch (_: Exception) { null }
        }

        private fun decodePrecision(photo: JSONObject, settings: ExportSettings): PhotoExportRequest? {
            if (photo.length() != 3) return null
            val format = when (photo.get("precisionSchema")) {
                PRECISION_SCHEMA -> RegularPrecisionFormat.PNG16
                DNG_PRECISION_SCHEMA -> RegularPrecisionFormat.DNG
                else -> return null
            }
            val source = photo.getJSONObject("precisionSource")
            if (source.length() != 5) return null
            val bytes = when (val stored = source.get("bytes")) {
                is Int -> stored.toLong()
                is Long -> stored
                else -> return null
            }
            val identity = RegularPrecisionSource.Identity(
                sha256 = source.get("sha256") as String,
                byteLength = bytes,
                width = source.get("width") as Int,
                height = source.get("height") as Int
            )
            val exposure = Float.fromBits(photo.get("exposureBits") as Int)
            return PhotoExportRequest(
                Uri.parse(source.get("uri") as String),
                settings,
                EditDocument(grade = Grade(exposure = exposure)),
                identity,
                format
            )
        }
    }
}

internal class PhotoExportController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val journal: PendingExportJournal,
    restorePending: Boolean,
    private val report: (String) -> Unit
) {
    private val resolver = context.contentResolver
    private val exportMaxPixels = GeometryMath.safeExportPixels(
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).memoryClass
    )
    private val initial = if (restorePending) journal.read(ExportWorkspace.PHOTO) else null
    val initialRecoveryId: String? = initial?.id
    val nativeRecoveryExpected: Boolean = initial?.restoreNativeDraft == true
    val recoveredRequest = initial?.takeIf { it.restoreNativeDraft }?.let(PhotoExportRequest::decode)
    val recoveredOwnerId: String? = initial?.let { it.nativeOwnerId ?: it.id }
    private val running = mutableStateOf(false)
    val inProgress: State<Boolean> = running

    var pending by mutableStateOf(initial)
        private set
    var launchId by mutableStateOf<String?>(null)
        private set
    var recoveryVisible by mutableStateOf(initial != null)
        private set
    var dialogVisible by mutableStateOf(false)
        private set
    var settings by mutableStateOf(recoveredRequest?.takeIf { it.precision == null }?.settings ?: ExportSettings())
        private set

    fun openDialog() { dialogVisible = true }
    fun closeDialog() { dialogVisible = false }
    fun updateSettings(next: ExportSettings) { settings = next }
    fun hideRecovery() { recoveryVisible = false }

    fun consumeLaunch(id: String) {
        if (launchId == id) launchId = null
    }

    fun onLaunchFailed(record: PendingExport, error: Exception) {
        val active = journal.read(ExportWorkspace.PHOTO) ?: return
        if (active.id != record.id || active.phase != PendingExportPhase.PICKING) return
        retainForRetry(active, error.message ?: "Could not open the destination picker")
    }

    fun onResult(record: PendingExport, result: ActivityResult) {
        try {
            val active = journal.read(ExportWorkspace.PHOTO)
            if (active == null || active.id != record.id || active.phase != PendingExportPhase.PICKING) return
            if (result.resultCode != Activity.RESULT_OK) {
                if (journal.cancelPicker(active)) {
                    pending = null
                    recoveryVisible = false
                    report("Export canceled")
                }
                return
            }
            val output = result.data?.data
            val request = PhotoExportRequest.decode(active)
            if (output == null || request == null) {
                retainForRetry(record, "The export destination or recipe could not be restored.")
                return
            }
            val claimed = journal.claim(active, output) ?: return
            pending = claimed
            write(output, request, claimed)
        } catch (error: Exception) {
            retainForRetry(record, error.message ?: "Could not start the export")
        }
    }

    fun request(source: Uri?, document: EditDocument, nativeOwnerId: String? = null) =
        requestExport(source, nativeOwnerId) { PhotoExportRequest(it, settings, document) }

    fun requestPrecision(
        source: Uri?,
        identity: RegularPrecisionSource.Identity,
        document: EditDocument,
        nativeOwnerId: String? = null,
        format: RegularPrecisionFormat = RegularPrecisionFormat.PNG16
    ) = requestExport(source, nativeOwnerId) {
        PhotoExportRequest(it, precisionExportSettings, document, identity, format)
    }

    private fun requestExport(
        source: Uri?,
        nativeOwnerId: String?,
        buildRequest: (Uri) -> PhotoExportRequest
    ) {
        if (source == null) return
        closeDialog()
        if (pending != null) {
            recoveryVisible = true
            return
        }
        try {
            val request = buildRequest(source)
            val target = when {
                request.precision != null -> "GZEditorPro_16bit"
                request.settings.preset == SocialPreset.ORIGINAL -> "GZEditorPro_Edit"
                else -> "GZEditorPro_" + request.settings.preset.name
            }
            val format = request.settings.format
            val record = journal.begin(ExportWorkspace.PHOTO, format.mime,
                target + "." + format.extension, request.encode(), nativeOwnerId)
            pending = record
            launchId = record.id
        } catch (_: EditDocumentCodec.RecipeTooLarge) {
            report("Could not prepare export: too many edit details. Remove some drawing or brush details and try again.")
        } catch (_: OutOfMemoryError) {
            report("Not enough memory to prepare this export. Your current edits are still open.")
        } catch (error: Exception) {
            report("Could not prepare export: " + (error.message ?: "local storage failed"))
        }
    }

    fun adoptNativeDisposition(records: List<PendingExport>) {
        val current = pending ?: return
        records.firstOrNull { it.workspace == ExportWorkspace.PHOTO && it.id == current.id }
            ?.let { pending = it }
    }

    fun resolveNativeDraft(ownerId: String): Boolean = try {
        pending?.let { record ->
            journal.suppressNativeRestore(record, ownerId)?.let { pending = it }
        }
        true
    } catch (_: Exception) {
        report("Could not record Discard. Your working photo is still open.")
        false
    }

    fun retry(record: PendingExport) {
        if (running.value) return
        try {
            val active = journal.read(ExportWorkspace.PHOTO)?.takeIf { it.id == record.id } ?: return
            val next = journal.retry(active)
            pending = next
            recoveryVisible = false
            launchId = next.id
        } catch (error: Exception) {
            report(error.message ?: "Could not retry the export")
        }
    }

    fun discard(record: PendingExport) {
        if (running.value) return
        try {
            if (journal.discard(record) && pending?.id == record.id) {
                pending = null
                recoveryVisible = false
            }
        } catch (error: Exception) {
            report(error.message ?: "Could not clear the export request")
        }
    }

    fun originalOutput(sourceSize: Pair<Int, Int>?, document: EditDocument): String {
        val (width, height) = sourceSize ?: return "Available after opening a photo"
        val (decodeWidth, decodeHeight) = ImagePipeline.decodeSize(
            width, height, ImagePipeline.EXPORT_MAX_EDGE, exportMaxPixels
        )
        val geometry = PhotoGeometryPlan(decodeWidth, decodeHeight, PhotoGeometry.from(document))
        val result = "${geometry.width} × ${geometry.height} pixels"
        return if (width != decodeWidth || height != decodeHeight) {
            "$result (limited by device memory or maximum image size)"
        } else result
    }

    private fun retainForRetry(record: PendingExport, message: String) {
        val failed = try {
            journal.failed(record)
        } catch (_: Exception) {
            // The last persisted phase still prevents another write on redelivery.
            journal.read(ExportWorkspace.PHOTO)?.takeIf { it.id == record.id }
        } ?: return
        if (pending?.id?.let { it != failed.id } == true) return
        pending = failed
        recoveryVisible = true
        report(message)
    }

    private fun write(output: Uri, request: PhotoExportRequest, record: PendingExport) {
        if (request.source == output) {
            retainForRetry(record, "Export destination cannot overwrite the original.")
            return
        }
        running.value = true
        scope.launch {
            closeDialog()
            recoveryVisible = false
            report("Exporting image…")
            try {
                val dimensions = if (request.precision == null) export(output, request, record)
                    else exportPrecision(output, request, record)
                if (journal.discard(record) && pending?.id == record.id) {
                    pending = null
                    report("Saved " + dimensions + " • Original unchanged")
                }
            } catch (cancelled: CancellationException) {
                // Keep the recorded phase so a new host can offer a new destination.
                throw cancelled
            } catch (_: OutOfMemoryError) {
                retainForRetry(record, if (request.precision == null) {
                    "Not enough memory to export. Choose a smaller size."
                } else {
                    "Export failed: not enough memory for this 16-bit PNG."
                })
            } catch (error: Exception) {
                retainForRetry(record, "Export failed: " + (error.message ?: "unknown error"))
            } finally {
                running.value = false
            }
        }
    }

    private suspend fun exportPrecision(output: Uri, request: PhotoExportRequest, record: PendingExport): String =
        withContext(Dispatchers.IO) {
            val identity = requireNotNull(request.precision)
            val input = resolver.openInputStream(request.source)
                ?: throw IOException("The precision photo source is unavailable.")
            val source = input.use { RegularDevelopSource.open(it, request.precisionFormat, identity) { ensureActive() } }
            writeStagedImage(context.cacheDir,
                openDestination = {
                    journal.copying(record)
                    resolver.openOutputStream(output, "wt")
                },
                checkActive = { ensureActive() }) { stream ->
                source.writePng(stream, request.edits.grade.exposure) { ensureActive() }
                true
            }
            "${identity.width} × ${identity.height} · 16-bit PNG"
        }

    private suspend fun export(output: Uri, request: PhotoExportRequest, record: PendingExport): String =
        withContext(Dispatchers.Default) {
            var decoded: Bitmap? = null
            var rendered: Bitmap? = null
            var sized: Bitmap? = null
            try {
                val source = ImagePipeline.decode(resolver, request.source,
                    ImagePipeline.EXPORT_MAX_EDGE, exportMaxPixels)
                decoded = source
                val full = ImagePipeline.render(source, request.edits) { ensureActive() }
                rendered = full
                val photo = ExportSizing.layout(full, request.settings)
                sized = photo
                withContext(Dispatchers.IO) {
                    writeStagedImage(context.cacheDir,
                        openDestination = {
                            journal.copying(record)
                            resolver.openOutputStream(output, "wt")
                        },
                        checkActive = { ensureActive() }) { stream ->
                        ImageExportWriter.write(photo, request.settings, stream)
                    }
                }
                photo.width.toString() + " × " + photo.height
            } finally {
                sized?.let { if (it !== rendered && !it.isRecycled) it.recycle() }
                rendered?.let { if (it !== decoded && !it.isRecycled) it.recycle() }
                decoded?.let { if (!it.isRecycled) it.recycle() }
            }
        }
}

@Composable
internal fun rememberPhotoExportController(
    journal: PendingExportJournal,
    restorePending: Boolean,
    report: (String) -> Unit
): PhotoExportController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestReport by rememberUpdatedState(report)
    val owner = remember(context, journal, restorePending) {
        PhotoExportController(context, scope, journal, restorePending) { latestReport(it) }
    }
    RecoverableExportPicker(
        pending = owner.pending,
        launchId = owner.launchId,
        onLaunch = owner::consumeLaunch,
        onLaunchFailed = owner::onLaunchFailed,
        onResult = owner::onResult
    )
    return owner
}

@Composable
internal fun PhotoExportDialogs(
    owner: PhotoExportController,
    source: Uri?,
    sourceSize: Pair<Int, Int>?,
    document: EditDocument,
    busy: Boolean,
    notice: String,
    nativeOwnerId: String? = null
) {
    val recovery = owner.pending
    if (owner.recoveryVisible && recovery != null && !busy && !owner.inProgress.value) {
        val recoverable = remember(recovery.id) { PhotoExportRequest.decode(recovery) != null }
        RecoverableExportDialog(
            request = recovery,
            unavailable = if (recoverable) null else "The previous export recipe could not be restored.",
            failure = notice.takeIf { it.startsWith("Export failed:") },
            onRetry = { owner.retry(recovery) },
            onDiscard = { owner.discard(recovery) },
            onDismiss = owner::hideRecovery
        )
    }
    if (owner.dialogVisible) {
        ExportDialog(
            settings = owner.settings,
            onSettings = owner::updateSettings,
            onSave = { owner.request(source, document, nativeOwnerId) },
            onDismiss = owner::closeDialog,
            originalOutput = owner.originalOutput(sourceSize, document)
        )
    }
}
