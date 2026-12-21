package com.greenezone.gzphotoeditor.ui

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.CropAdjustment
import com.greenezone.gzphotoeditor.editor.AutoEnhanceMath
import com.greenezone.gzphotoeditor.editor.BrushPoint
import com.greenezone.gzphotoeditor.editor.BrushStroke
import com.greenezone.gzphotoeditor.editor.DevelopControl
import com.greenezone.gzphotoeditor.editor.DngSensor
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.RegularFrameControl
import com.greenezone.gzphotoeditor.editor.RegularJpegRights
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CropFrame
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProImageGeometry
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProPrecisionBridge
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.CropMath
import com.greenezone.gzphotoeditor.editor.CropRatio
import com.greenezone.gzphotoeditor.editor.InkMath
import com.greenezone.gzphotoeditor.editor.InkStroke
import com.greenezone.gzphotoeditor.editor.ProStrokeSampling
import com.greenezone.gzphotoeditor.editor.CreativeRaster
import com.greenezone.gzphotoeditor.editor.TextOverlay
import com.greenezone.gzphotoeditor.editor.StickerOverlay
import com.greenezone.gzphotoeditor.editor.regularStickerBitmaps
import com.greenezone.gzphotoeditor.editor.EditHistory
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.GeometryMath
import com.greenezone.gzphotoeditor.editor.PhotoGeometryPlan
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.ImagePipeline
import com.greenezone.gzphotoeditor.editor.ProMaskSource
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import com.greenezone.gzphotoeditor.editor.RegularCatalogCodec
import com.greenezone.gzphotoeditor.editor.RegularCatalogDuplicates
import com.greenezone.gzphotoeditor.editor.RegularCatalogStore
import com.greenezone.gzphotoeditor.editor.RegularDevelopSource
import com.greenezone.gzphotoeditor.editor.RegularDngSource
import com.greenezone.gzphotoeditor.editor.inputWorkingProfile
import com.greenezone.gzphotoeditor.editor.HDR_PQ_PEAK
import com.greenezone.gzphotoeditor.editor.HDR_PQ_REFERENCE_WHITE
import com.greenezone.gzphotoeditor.editor.RegularHdrDevelop
import com.greenezone.gzphotoeditor.editor.RegularHdrLinearSource
import com.greenezone.gzphotoeditor.editor.RegularHdrSource
import com.greenezone.gzphotoeditor.editor.RegularFocusDevelop
import com.greenezone.gzphotoeditor.editor.RegularFocusSource
import com.greenezone.gzphotoeditor.editor.RegularPanoramaSource
import com.greenezone.gzphotoeditor.editor.RegularOutputProof
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularRawCameraCapability
import com.greenezone.gzphotoeditor.editor.RegularRawCameraSource
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.RegularPrecisionAutoWhiteBalance
import com.greenezone.gzphotoeditor.editor.recommendAutoTone
import com.greenezone.gzphotoeditor.editor.profiledRows
import com.greenezone.gzphotoeditor.editor.retarget
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularPortablePhotoFile
import com.greenezone.gzphotoeditor.editor.RegularPortablePhotoRecipe
import com.greenezone.gzphotoeditor.editor.RegularStickerBitmaps
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import com.greenezone.gzphotoeditor.editor.RegularTiffSource
import com.greenezone.gzphotoeditor.editor.supportsRawSizedDelivery
import com.greenezone.gzphotoeditor.editor.supportsWorkingProfile
import com.greenezone.gzphotoeditor.editor.supportsLensCalibration
import com.greenezone.gzphotoeditor.editor.LocalMask
import com.greenezone.gzphotoeditor.editor.Look
import com.greenezone.gzphotoeditor.editor.Looks
import com.greenezone.gzphotoeditor.editor.MaskKind
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.ProjectSaveIntent
import com.greenezone.gzphotoeditor.editor.ProjectSaveResult
import com.greenezone.gzphotoeditor.editor.ProjectSaveFailure
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.ProMath
import com.greenezone.gzphotoeditor.editor.ProSaveTarget
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.NativeRegularNamedOpen
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.NativeWorkCatalog
import com.greenezone.gzphotoeditor.editor.NativeWorkLoaded
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeRegularDevelopTarget
import com.greenezone.gzphotoeditor.editor.NativeRegularDrawState
import com.greenezone.gzphotoeditor.editor.NativeRegularStrokeMode
import com.greenezone.gzphotoeditor.editor.NativeRegularViewport
import com.greenezone.gzphotoeditor.editor.NativeProState
import com.greenezone.gzphotoeditor.editor.NativeProViewContext
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkPrepared
import com.greenezone.gzphotoeditor.editor.NativeWorkRef
import com.greenezone.gzphotoeditor.editor.NativeManifestRef
import com.greenezone.gzphotoeditor.editor.NativeDerivativeRef
import com.greenezone.gzphotoeditor.editor.NativeRevisionRef
import com.greenezone.gzphotoeditor.editor.ProLinkedFinishRef
import com.greenezone.gzphotoeditor.editor.ProLinkGrantLeases
import com.greenezone.gzphotoeditor.editor.ProWorkBaseline
import com.greenezone.gzphotoeditor.editor.PrivacyEdit
import com.greenezone.gzphotoeditor.editor.PrivacyKind
import com.greenezone.gzphotoeditor.editor.PhotoGeometry
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.PendingProExportRecipe
import com.greenezone.gzphotoeditor.editor.PrivacyMath
import com.greenezone.gzphotoeditor.editor.PrivacyRaster
import com.greenezone.gzphotoeditor.editor.SavedLooks
import com.greenezone.gzphotoeditor.editor.SavedPhotoProjectMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

private class ProWorkingSaveReceipt(val expected: NativeWorkState) {
    val result = CompletableDeferred<NativeWorkFailure?>()
}

private data class PhotoReplacement(
    val uri: Uri,
    val edits: EditDocument? = null,
    val projectName: String? = null,
    val projectRef: NamedProjectRef? = null,
    val precisionFormat: RegularPrecisionFormat? = null,
    val catalogOpen: CatalogPhotoOpen? = null,
    val hdrMerge: PreparedHdrMerge? = null,
    val focusStack: PreparedFocusStack? = null,
    val panorama: PreparedPanorama? = null,
    val reblendPrior: NativeWorkState? = null,
    val packagedPhoto: RegularPortablePhotoFile.Imported? = null,
    val assignedPrecisionSource: RegularPrecisionSource.Identity? = null,
    val ordinaryOriginalProof: ProMaskSourceRef? = null
)

private class RegularNamedOriginalRequest(
    val replacement: PhotoReplacement,
    val departure: PhotoDeparture
) {
    val project = requireNotNull(replacement.projectRef)
}

private data class PrecisionSourceProfileChoice(
    val token: WorkspaceOperationToken,
    val uri: Uri,
    val format: RegularPrecisionFormat,
    val untagged: RegularPrecisionSource.OpenResult.AssignmentRequired
)

private val regularOriginalGrants = ProLinkGrantLeases()

private fun holdRegularOriginalGrant(resolver: ContentResolver, uri: Uri): ProLinkGrantLeases.Lease? {
    val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
    return try {
        regularOriginalGrants.hold(uri.toString(),
            alreadyHeld = { resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission } },
            acquire = { resolver.takePersistableUriPermission(uri, read) },
            release = {
                try {
                    resolver.releasePersistableUriPermission(uri, read)
                } catch (_: SecurityException) {
                    // The provider may already have revoked access.
                }
            })
    } catch (_: SecurityException) {
        // An app-owned URI may already be readable without an additional grant.
        null
    }
}

private class RegularDraftOriginalRequest(
    val ref: NativeWorkRef,
    val format: RegularPrecisionFormat?,
    val departure: PhotoDeparture,
    val ownsEditor: () -> Boolean
)

private class RegularActiveOriginalRequest(
    val ref: NativeWorkRef,
    val catalogRevision: Long,
    val editor: WorkspaceOperationToken
)

private enum class RegularActiveOriginalStatus(val message: String) {
    CHOOSE("Choose the original file used by this working photo."),
    WRONG_FILE("The file could not be verified as the exact original. The working photo is unchanged."),
    STALE("This working photo changed. Reopen the editor to try again."),
    UNAVAILABLE("The working photo could not be restored. Try again."),
    LOW_MEMORY("There is not enough memory to restore the working photo.")
}

private enum class CatalogPick { PHOTO, MULTIPLE_PHOTOS, DNG, CAMERA_RAW, MULTIPLE_CAMERA_RAW }

private data class InkTransformRequest(
    val owner: String,
    val revision: Long,
    val document: EditDocument,
    val index: Int,
    val aspect: Float
)

private data class CatalogPickerRequest(val id: UUID, val pick: CatalogPick)

internal fun regularDngPickerMimeTypes(): Array<String> =
    arrayOf("image/x-adobe-dng", "image/dng", "image/tiff", "application/octet-stream")

internal fun regularCatalogPhotoMimeTypes(): Array<String> = arrayOf("image/jpeg", "image/png", "image/tiff")

internal fun regularCameraRawPickerMimeTypes(): Array<String> =
    arrayOf("image/x-nikon-nef", "image/nef", "image/x-canon-cr2", "image/cr2",
        "image/x-sony-arw", "image/arw", "application/octet-stream")

private data class CatalogPhotoOpen(
    val target: RegularCatalogItemTarget,
    val source: RegularCatalog.SourceAsset
)

private data class CatalogNamedOriginal(
    val departure: PhotoDeparture,
    val named: NamedProjectRef,
    val manifest: NativeManifestRef,
    val catalogIdentity: RegularCatalogCodec.Identity,
    val asset: RegularCatalog.SourceAsset
)

internal data class CatalogMediaIdentity(val sha256: String, val byteLength: Long) {
    init {
        require(sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' } &&
            byteLength in 1L..CATALOG_MEDIA_LIMIT) { "Invalid catalog photo identity." }
    }
}

internal data class CatalogMedia(
    val bitmap: Bitmap,
    val dimensions: Pair<Int, Int>,
    val identity: CatalogMediaIdentity
)

private fun RegularCatalog.SourceAsset.mediaIdentity() = CatalogMediaIdentity(sha256, byteLength)

private fun RegularCatalog.matchingOriginal(source: RegularCatalog.SourceAsset): RegularCatalog.SourceAsset =
    query().asSequence().mapNotNull { sourceAsset(it.sourceAssetId) }
        .firstOrNull { it.copy(id = source.id) == source } ?: source

private suspend fun catalogPhotoName(resolver: ContentResolver, uri: Uri): String = withContext(Dispatchers.IO) {
    val display = try {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) { null }
    display?.substringBeforeLast('.')?.take(RegularCatalog.MAX_NAME_CHARS)
        ?.takeIf(String::isNotBlank) ?: "Photo"
}

internal val RegularCanvasViewportKey = SemanticsPropertyKey<NativeRegularViewport>("RegularCanvasViewport")

/** A process test can suspend a prepared Regular checkpoint before it enters the catalog writer. */
internal object StandaloneRegularCheckpointProbe {
    @Volatile
    var beforePublish: (suspend (NativeWorkRef, NativeWorkState) -> Unit)? = null
}

internal class RegularEmptyProBackReady(
    val mountToken: Any,
    val host: View,
    val generation: Int,
    private val matchesCurrent: () -> Boolean
) {
    fun isCurrent(): Boolean = matchesCurrent()
}

/** Observes applied empty Pro readiness inside one opt-in Regular host. */
internal val LocalRegularEmptyProBackReadiness =
    staticCompositionLocalOf<((Any, RegularEmptyProBackReady?) -> Unit)?> { null }

private class RegularEmptyProBackMount(val host: View) {
    var active = true
}

private data class RegularViewportCheckpoint(val viewport: NativeRegularViewport, val ordinalRevision: Long?)

private const val CATALOG_SOURCE_PREFIX = "regular-catalog:"
private const val CATALOG_MEDIA_LIMIT = 56L * 1024 * 1024
private const val CATALOG_IMPORT_LIMIT = 100
private const val CATALOG_ORDINARY_MEDIA_NOTICE =
    "Choose an 8-bit JPEG or PNG, or a supported 16-bit sRGB or Display P3 PNG or TIFF. Use Import DNG photo for supported RAW originals."

private fun catalogPngDepth(input: RandomAccessFile): Int? {
    if (input.length() < 33 || input.readLong() != -8552249625308161526L ||
        input.readInt() != 13 || input.readInt() != 0x49484452 ||
        input.readInt() <= 0 || input.readInt() <= 0) return null
    return input.readUnsignedByte()
}

/** Test the stored image precision before handing the same staged bytes to ImageDecoder. */
private fun isSupportedCatalogMedia(file: File, checkActive: () -> Unit): Boolean =
    RandomAccessFile(file, "r").use { input ->
        if (input.length() < 33) return@use false
        catalogPngDepth(input)?.let { return@use it == 8 }
        input.seek(0)
        if (input.readUnsignedShort() != 0xFFD8) return@use false
        while (input.filePointer + 4 < input.length()) {
            checkActive()
            if (input.readUnsignedByte() != 0xFF) return@use false
            var marker = input.readUnsignedByte()
            while (marker == 0xFF && input.filePointer < input.length()) {
                checkActive()
                marker = input.readUnsignedByte()
            }
            if (marker == 0x00 || marker == 0xDA || marker == 0xD9 ||
                input.filePointer + 2 > input.length()) return@use false
            val segmentSize = input.readUnsignedShort()
            val end = input.filePointer + segmentSize - 2L
            if (segmentSize < 2 || end > input.length()) return@use false
            if (marker in 0xC0..0xC2) {
                return@use segmentSize >= 8 && input.readUnsignedByte() == 8
            }
            input.seek(end)
        }
        false
    }

internal suspend fun <T> readVerifiedCatalogBytes(
    context: Context, uri: Uri, expected: CatalogMediaIdentity?,
    read: (File, CatalogMediaIdentity, () -> Unit) -> T
): T = withContext(Dispatchers.IO) {
    val job = currentCoroutineContext()
    fun check() = job.ensureActive()
    if (uri.scheme != "content") throw IOException("Choose a photo from a document provider.")
    val stage = File.createTempFile("regular-catalog-media-", ".img", context.cacheDir)
    try {
        val digest = MessageDigest.getInstance("SHA-256")
        var byteLength = 0L
        val limit = minOf(CATALOG_MEDIA_LIMIT, expected?.byteLength ?: CATALOG_MEDIA_LIMIT)
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IOException("The catalog photo is unavailable.")
        input.use { source ->
            stage.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    check()
                    val count = source.read(buffer, 0, minOf(buffer.size.toLong(), limit - byteLength + 1).toInt())
                    if (count < 0) break
                    if (count == 0) throw IOException("The source stream ended unexpectedly.")
                    byteLength += count
                    if (byteLength > limit) throw IOException(if (expected != null) {
                        "The catalog source has changed."
                    } else "This photo exceeds the catalog size limit.")
                    digest.update(buffer, 0, count)
                    output.write(buffer, 0, count)
                }
            }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
        if (expected != null && (sha != expected.sha256 || byteLength != expected.byteLength)) {
            throw IOException("The catalog source has changed.")
        }
        read(stage, CatalogMediaIdentity(sha, byteLength), ::check)
    } finally {
        stage.delete()
    }
}

private fun decodeCatalogRaster(
    stage: File, identity: CatalogMediaIdentity, maxEdge: Int, maxPixels: Long,
    checkActive: () -> Unit, onDecoded: (Bitmap) -> Unit
): CatalogMedia {
    if (!isSupportedCatalogMedia(stage, checkActive)) throw IOException(CATALOG_ORDINARY_MEDIA_NOTICE)
    var dimensions: Pair<Int, Int>? = null
    val bitmap = ImagePipeline.decodeSource(
        ImageDecoder.createSource(stage), maxEdge, maxPixels
    ) { w, h -> dimensions = w to h }
    onDecoded(bitmap)
    checkActive()
    return CatalogMedia(bitmap, checkNotNull(dimensions), identity)
}

internal suspend fun readCatalogMedia(
    context: Context,
    uri: Uri,
    expected: CatalogMediaIdentity? = null,
    maxEdge: Int = ImagePipeline.PREVIEW_MAX_EDGE,
    maxPixels: Long = 2_000_000L
): CatalogMedia {
    var unowned: Bitmap? = null
    var transferred = false
    try {
        val media = readVerifiedCatalogBytes(context, uri, expected) { stage, identity, check ->
            decodeCatalogRaster(stage, identity, maxEdge, maxPixels, check) { unowned = it }
        }
        currentCoroutineContext().ensureActive()
        transferred = true
        return media
    } finally {
        if (!transferred) unowned?.recycle()
    }
}

private suspend fun readNewCatalogAsset(
    context: Context, uri: Uri, pick: CatalogPick
): RegularCatalog.SourceAsset = readVerifiedCatalogBytes(context, uri, null) { stage, identity, check ->
    if (pick == CatalogPick.CAMERA_RAW) {
        val exif = ExifInterface(stage.absolutePath)
        val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim()
        val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()
        val camera = RegularRawCameraCapability.entries.singleOrNull { it.matchesCameraTags(make, model) }
            ?: throw IOException("This camera RAW does not match a registered camera variant.")
        val expected = RegularPrecisionSource.Identity(identity.sha256, identity.byteLength, camera.width, camera.height)
        stage.inputStream().use { RegularRawCameraSource.open(it, camera, expected, check) }
        return@readVerifiedCatalogBytes RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(),
            identity.sha256, identity.byteLength, rawCamera = camera)
    }
    if (pick == CatalogPick.DNG) {
        val source = stage.inputStream().use { RegularDngSource.open(it, cancelCheck = check) }
        require(source.identity.sha256 == identity.sha256 && source.identity.byteLength == identity.byteLength)
        val (width, height) = source.identity.width to source.identity.height
        val linear = source.metadata.bayer == null
        return@readVerifiedCatalogBytes RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(),
            identity.sha256, identity.byteLength, bayerDng = if (linear) null else RegularCatalog.BayerDng(width, height),
            linearDng = if (linear) RegularCatalog.LinearDng(width, height) else null)
    }
    val signature = RandomAccessFile(stage, "r").use { if (it.length() >= 4) it.readInt() else 0 }
    // Both byte orders are accepted by the same bounded classic TIFF reader as standalone Develop.
    if (signature == 0x49492A00 || signature == 0x4D4D002A) {
        val source = stage.inputStream().use { RegularTiffSource.open(it, cancelCheck = check) }
        require(source.identity.sha256 == identity.sha256 && source.identity.byteLength == identity.byteLength)
        val profile = requireNotNull(source.inputWorkingProfile())
        return@readVerifiedCatalogBytes RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(),
            identity.sha256, identity.byteLength,
            tiff16 = RegularCatalog.Tiff16(source.identity.width, source.identity.height, profile))
    }
    val native = if (RandomAccessFile(stage, "r").use(::catalogPngDepth) == 16) {
        val source = try {
            stage.inputStream().use { RegularPrecisionSource.openCatalog(it, cancelCheck = check) }
        } catch (unsupported: IOException) {
            if (unsupported.message != "An explicit sRGB or supported embedded ICC profile is required.") throw unsupported
            throw IOException(CATALOG_ORDINARY_MEDIA_NOTICE, unsupported)
        }
        require(source.identity.sha256 == identity.sha256 && source.identity.byteLength == identity.byteLength)
        source
    } else {
        var bitmap: Bitmap? = null
        try {
            decodeCatalogRaster(stage, identity, ImagePipeline.PREVIEW_MAX_EDGE, 2_000_000L, check) { bitmap = it }
        } finally {
            bitmap?.recycle()
        }
        null
    }
    return@readVerifiedCatalogBytes RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(),
        identity.sha256, identity.byteLength,
        png16Srgb = native?.takeIf { it.colorSpace == PrecisionTiff16.ColorSpace.SRGB }?.identity?.let {
            RegularCatalog.Png16Srgb(it.width, it.height)
        },
        png16DisplayP3 = native?.takeIf { it.colorSpace == PrecisionTiff16.ColorSpace.DISPLAY_P3 }?.identity?.let {
            RegularCatalog.Png16DisplayP3(it.width, it.height)
        })
}

private suspend fun prepareCatalogDngPhoto(
    context: Context, uri: Uri, edits: EditDocument?, expected: RegularPrecisionSource.Identity,
    asset: RegularCatalog.SourceAsset
): PreparedRegularPhoto {
    val photo = preparePrecisionPhoto(context, uri, edits, expected, RegularPrecisionFormat.DNG)
    try {
        asset.verifyDngLayout(photo.precision as? RegularDngSource
            ?: throw IOException("The Catalog DNG source could not be verified."))
        return photo
    } catch (failure: IOException) {
        photo.discard()
        throw failure
    }
}

private suspend fun prepareCatalogPhoto(
    context: Context,
    uri: Uri,
    identity: CatalogMediaIdentity,
    edits: EditDocument?
): PreparedRegularPhoto {
    val media = readCatalogMedia(context, uri, identity)
    var rendered: Bitmap? = null
    var transferred = false
    try {
        val preview = if (edits != null && (edits.privacy.isNotEmpty() || edits.creative.stickers.isNotEmpty())) {
            withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                ImagePipeline.renderWithStickers(media.bitmap, edits, regularStickerBitmaps(context)) {
                    job.ensureActive()
                }.also { rendered = it }
            }
        } else media.bitmap
        currentCoroutineContext().ensureActive()
        val prepared = PreparedRegularPhoto(media.bitmap, media.dimensions, preview, catalogIdentity = media.identity)
        transferred = true
        return prepared
    } finally {
        if (!transferred) {
            if (rendered !== media.bitmap) rendered?.recycle()
            media.bitmap.recycle()
        }
    }
}


private fun RegularDevelopSource.sizedExportProfile(document: EditDocument): PrecisionTiff16.ColorSpace? =
    inputWorkingProfile()?.let { document.precisionProfile.working(it).space }
        ?: PrecisionTiff16.ColorSpace.SRGB.takeIf { format.supportsRawSizedDelivery() }

private enum class PhotoDepartureKind {
    CLOSE, BACK, WORKSPACE, PICK_PHOTO, PICK_PRECISION, PICK_HDR_PQ, PICK_DNG, PICK_TIFF, MERGE_HDR, STACK_FOCUS, STITCH_PANORAMA, OPEN_PROJECT, REPLACE_PHOTO, PICK_NEF, PICK_NIKON_D2H, PICK_CANON_350D, PICK_CANON_450D, PICK_CANON_400D, PICK_CANON_40D, PICK_CANON_30D, PICK_CANON_1000D, PICK_CANON_20D, PICK_SONY_A7S_III, PICK_CANON_500D
}
private data class PhotoDeparture(
    val token: WorkspaceOperationToken,
    val kind: PhotoDepartureKind,
    val workspace: WorkspaceMode? = null,
    val replacement: PhotoReplacement? = null,
    val discard: Boolean = false
)

private data class CollageTileApplyTarget(
    val entry: CollagePhoto,
    val child: CollageChildRevision,
    val gestureEpoch: Long,
    val uiEpoch: Long,
    val uri: Uri?,
    val source: ProMaskSourceRef?,
    val edits: EditDocument
)

private sealed interface CollageTileApplyAction {
    val target: CollageTileApplyTarget

    data class Done(override val target: CollageTileApplyTarget) : CollageTileApplyAction
    class Exit(override val target: CollageTileApplyTarget, val workspace: WorkspaceMode?) : CollageTileApplyAction
}

private class CollageTileApplyCheck {
    var job: Job? = null
}

/**
 * Image-first editor. The image covers the entire canvas behind lightweight chrome.
 * One tap hides the controls; a second tap restores them. Do not show a vertical
 * adjustment list or constrain the image to a short preview box.
 */
@Composable
fun PhotoEditorScreen(
    initialCollagePhoto: CollagePhoto? = null,
    onDoneCollagePhoto: ((CollagePhoto) -> Unit)? = null,
    onCancelCollagePhoto: (() -> Unit)? = null,
    onRequestCollageWorkspace: ((WorkspaceMode, CollagePhoto?) -> Unit)? = null,
    savePhotoProject: ((Context, ProjectSaveIntent, Uri, EditDocument) -> ProjectSaveResult)? = null,
    onDeleteCollageWork: (() -> Unit)? = null,
    beforeInlineWorkspaceSave: suspend (ProjectSaveIntent) -> Unit = {},
    recoverStandaloneRegular: Boolean = false,
    beforeNativeOpenPublication: suspend () -> Unit = {},
    restoredCollageChild: CollageChildPhotoState? = null,
    onCollageChildCheckpoint: ((CollageChildPhotoState?) -> Unit)? = null,
    registerCollageChildCloseState: (((() -> CollageChildRevision?)?) -> Unit)? = null,
    canKeepCollageChildDraft: (CollageChildRevision) -> Boolean = { false },
    onKeepCollageChildDraft: ((CollageChildRevision) -> Boolean)? = null,
    onNativeRestoreStage: ((String) -> Unit)? = null,
    onNativeExportStage: ((String) -> Unit)? = null,
    onVerifiedProCheckpoint: ((File) -> Unit)? = null,
    collageTilePublishing: () -> Boolean = { false }
) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    // The parent Collage record changes only through Apply or Done. Keep this
    // entry snapshot immutable while the nested editor loads/saves other media.
    val tileEntryBaseline = remember(initialCollagePhoto) { initialCollagePhoto }
    val liveCollageEntry by rememberUpdatedState(initialCollagePhoto)
    val tilePublishing by rememberUpdatedState(collageTilePublishing)

    val startupJournal = remember(context) { PendingExportJournal(context.filesDir) }
    val nativeStore = remember(context) { NativeWorkStore(context) }
    val standaloneRegularWriter = remember(nativeStore) { Mutex() }
    val regularCatalogStore = remember(context) { RegularCatalogStore(context) }
    var showCatalog by remember(context) { mutableStateOf(false) }
    var showRegularBatch by remember(context) { mutableStateOf(false) }
    var regularCatalogBackup by remember(context) { mutableStateOf<RegularCatalogBackupRequest?>(null) }
    var catalogXmpSelection by remember(context) { mutableStateOf<RegularCatalogXmpSelection?>(null) }
    var catalogFilters by remember(context) { mutableStateOf(RegularCatalogFilters()) }
    var catalogSort by remember(context) { mutableStateOf(RegularCatalog.SortOrder.ADDED) }
    var catalogSnapshot by remember(context) { mutableStateOf<RegularCatalogStore.Snapshot?>(null) }
    var catalogUnreadable by remember(context) { mutableStateOf<RegularCatalogStore.UnreadableIdentity?>(null) }
    var catalogDuplicateReport by remember(context) { mutableStateOf<RegularCatalogDuplicates.Report?>(null) }
    var catalogDuplicateJob by remember(context) { mutableStateOf<Job?>(null) }
    var catalogDuplicateCancelling by remember(context) { mutableStateOf(false) }
    var catalogBusy by remember(context) { mutableStateOf(false) }
    var catalogStatus by remember(context) { mutableStateOf<String?>(null) }
    var catalogSelectedItem by remember(context) { mutableStateOf<UUID?>(null) }
    var catalogSelectedCollection by remember(context) { mutableStateOf<UUID?>(null) }
    var catalogCollectionSelectionToken by remember(context) { mutableStateOf(Any()) }
    var catalogPickerRequest by remember(context) { mutableStateOf<CatalogPickerRequest?>(null) }
    val needsNativeRestore = remember(nativeStore, tileEntryBaseline) {
        tileEntryBaseline == null && nativeStore.hasRecoveryRecord()
    }
    var nativeReady by remember(context, tileEntryBaseline) { mutableStateOf(!needsNativeRestore) }
    var nativeCatalog by remember(context) { mutableStateOf<NativeWorkCatalog?>(null) }
    var nativeActive by remember(context) { mutableStateOf<NativeWorkLoaded?>(null) }
    var proWorkingSaveReceipt by remember(context) { mutableStateOf<ProWorkingSaveReceipt?>(null) }
    var stagedNamedPro by remember(context) { mutableStateOf<PreparedNamedWorkspace?>(null) }
    var inlineProSaveAcknowledgement by remember(context) { mutableStateOf<ProInlineSaveAcknowledgement?>(null) }
    var nativeOpenError by remember(context) { mutableStateOf<String?>(null) }
    var activeOriginalRequest by remember(context) { mutableStateOf<RegularActiveOriginalRequest?>(null) }
    var activeOriginalPicker by remember(context) { mutableStateOf<Any?>(null) }
    var activeOriginalStatus by remember(context) { mutableStateOf(RegularActiveOriginalStatus.CHOOSE) }
    var draftOriginalRequest by remember(context) { mutableStateOf<RegularDraftOriginalRequest?>(null) }
    var draftOriginalPicker by remember(context) { mutableStateOf<Any?>(null) }
    var namedOriginalRequest by remember(context) { mutableStateOf<RegularNamedOriginalRequest?>(null) }
    var catalogNamedOriginal by remember(context) { mutableStateOf<CatalogNamedOriginal?>(null) }
    var namedOriginalPicker by remember(context) { mutableStateOf<Any?>(null) }
    val latestNamedPreparation by rememberUpdatedState(stagedNamedPro)
    DisposableEffect(context) {
        onDispose { latestNamedPreparation?.photo?.discard() }
    }
    val startupWorkspace = remember(startupJournal, tileEntryBaseline) {
        if (tileEntryBaseline == null) startupJournal.latestWorkspace() else null
    }
    val coldExport = remember(startupWorkspace) {
        startupWorkspace?.takeIf { it == ExportWorkspace.PRO || it == ExportWorkspace.COLLAGE }
            ?.let(startupJournal::read)
    }
    val recoveredWorkspace = when (startupWorkspace) {
        ExportWorkspace.PRO -> WorkspaceMode.PRO
        ExportWorkspace.COLLAGE -> WorkspaceMode.COLLAGE
        ExportWorkspace.GIF -> WorkspaceMode.GIF
        else -> WorkspaceMode.PHOTO
    }
    var workspaceNavigation by remember {
        mutableStateOf(WorkspaceNavigation(current = recoveredWorkspace))
    }
    var collageDocument by remember {
        val restored = coldExport?.takeIf { it.workspace == ExportWorkspace.COLLAGE && it.restoreNativeDraft }
            ?.let { PendingImageRecipe.decode(it.recipe) }
            ?.payload?.let(CollageStore::decode)
        mutableStateOf(restored ?: CollageDocument())
    }
    var collageSession by remember {
        val recovered = coldExport?.takeIf { it.workspace == ExportWorkspace.COLLAGE && it.restoreNativeDraft }
        mutableStateOf(if (recovered == null) CollageWorkspaceSession() else CollageWorkspaceSession(
            documentId = recovered.nativeOwnerId ?: recovered.id, entryDocument = CollageDocument()))
    }
    val recoveredPro = remember(coldExport) {
        coldExport?.takeIf { it.workspace == ExportWorkspace.PRO && it.restoreNativeDraft }
            ?.let(PendingProExportRecipe::recoverProject)
    }
    var proMountGeneration by remember { mutableIntStateOf(0) }
    var proDocument by remember { mutableStateOf(recoveredPro?.document ?: ProDocument()) }
    var proSession by remember {
        val restored = recoveredPro?.let {
            ProWorkspaceSession(documentEstablished = true, resetDocument = it.resetDocument,
                entryDocument = ProDocument(), saveTarget = ProSaveTarget(
                    nativeOwnerId = coldExport?.let { pending -> pending.nativeOwnerId ?: pending.id }))
        }
        mutableStateOf(restored ?: ProWorkspaceSession())
    }
    var gifDocument by remember { mutableStateOf(GifDocument()) }
    var gifSession by remember { mutableStateOf(GifWorkspaceSession()) }

    var sourceUri by remember { mutableStateOf<Uri?>(null) }
    var original by remember { mutableStateOf<Bitmap?>(null) }
    var precisionSource by remember { mutableStateOf<RegularDevelopSource?>(null) }
    var outputProof by remember(sourceUri, precisionSource) { mutableStateOf<RegularOutputProof?>(null) }
    var widePreviewRequested by remember(sourceUri, precisionSource) { mutableStateOf(false) }
    var hdrPreviewRequested by remember(sourceUri, precisionSource) { mutableStateOf(false) }
    var catalogIdentity by remember { mutableStateOf<CatalogMediaIdentity?>(null) }
    var sourceSize by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val previewState = remember { RegularPhotoPreviewState() }
    var liveGesture by remember { mutableStateOf(false) }
    var painting by remember { mutableStateOf(false) }
    var document by remember { mutableStateOf(EditDocument()) }
    var history by remember { mutableStateOf(EditHistory()) }
    var gestureStart by remember { mutableStateOf<EditDocument?>(null) }

    var chromeVisible by remember { mutableStateOf(true) }
    var topChromeHeight by remember { mutableIntStateOf(0) }
    var bottomChromeHeight by remember { mutableIntStateOf(0) }
    var selectedTab by remember { mutableStateOf(EditTab.LOOKS) }
    var activeLook by remember { mutableStateOf("none") }
    var selectedPrivacy by remember { mutableIntStateOf(0) }
    var compare by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var panY by remember { mutableFloatStateOf(0f) }
    var canvasViewportSize by remember { mutableStateOf(IntSize.Zero) }
    var settledRegularViewport by remember { mutableStateOf<RegularViewportCheckpoint?>(null) }
    var pendingRestoredViewport by remember { mutableStateOf<NativeRegularViewport?>(null) }
    var notice by remember { mutableStateOf("") }
    var exportNoticeVersion by remember { mutableIntStateOf(0) }
    var operationBusy by remember { mutableStateOf(false) }
    val busy by remember { derivedStateOf { operationBusy || tilePublishing() } }
    val photoExport = rememberPhotoExportController(
        startupJournal, restorePending = tileEntryBaseline == null, onExportStage = onNativeExportStage
    ) {
        exportNoticeVersion++
        notice = it
    }
    val exporting by photoExport.inProgress
    var loadingToken by remember { mutableIntStateOf(0) }
    var creativeTools by remember { mutableStateOf(CreativeToolState()) }
    var dockMixerTarget by remember { mutableStateOf<MixerTarget?>(null) }
    var dockDevelopTarget by remember { mutableStateOf<DevelopDockTarget?>(null) }
    var dockFrameControl by remember { mutableStateOf<RegularFrameControl?>(null) }
    var dockCropAdjustment by remember { mutableStateOf<CropAdjustment?>(null) }
    var dockPrecisionControl by remember { mutableStateOf(DevelopControl.EXPOSURE) }
    var currentInk by remember { mutableStateOf<InkStroke?>(null) }
    var previousInkErasePoint by remember { mutableStateOf<BrushPoint?>(null) }
    var inkMove by remember { mutableStateOf<InkMath.StrokeMove?>(null) }
    var inkTransform by remember { mutableStateOf<InkTransformRequest?>(null) }
    var showTextDialog by remember { mutableStateOf(false) }
    var textDraft by remember { mutableStateOf("") }
    var editingTextIndex by remember { mutableIntStateOf(-1) }
    var baselineUri by remember { mutableStateOf<String?>(null) }
    var baselineDocument by remember { mutableStateOf(EditDocument()) }
    var photoEntryDocument by remember { mutableStateOf(EditDocument()) }
    var collageSourceIdentity by remember { mutableStateOf(initialCollagePhoto?.sourceIdentity) }
    var showRegularExit by remember { mutableStateOf(false) }
    var replacement by remember { mutableStateOf<PhotoReplacement?>(null) }
    var replacementAfterSave by remember { mutableStateOf(false) }
    var projectDeleteRef by remember { mutableStateOf<NamedProjectRef?>(null) }
    var switchRequest by remember { mutableStateOf<RegularProSwitchRequest?>(null) }
    var switchName by remember { mutableStateOf<String?>(null) }
    var switchCollision by remember { mutableStateOf<NamedProjectRef?>(null) }
    var switchError by remember { mutableStateOf<String?>(null) }
    var switchBusy by remember { mutableStateOf(false) }
    var switchCommitting by remember { mutableStateOf(false) }
    var tileExit by remember { mutableStateOf<CollageTileApplyAction.Exit?>(null) }
    var tileApplyCheck by remember { mutableStateOf<CollageTileApplyCheck?>(null) }
    var closeAfterProjectSave by remember { mutableStateOf(false) }

    var photoOwnerId by remember { mutableStateOf(UUID.randomUUID().toString()) }
    var contentRevision by remember { mutableStateOf(0L) }
    var activePhotoProject by remember { mutableStateOf<NamedProjectRef?>(null) }
    var pendingDeparture by remember { mutableStateOf<PhotoDeparture?>(null) }
    var precisionSourceProfileChoice by remember { mutableStateOf<PrecisionSourceProfileChoice?>(null) }
    var photoPackageTransfer by remember { mutableStateOf<RegularPhotoPackageTransfer?>(null) }
    var photoPackageChoice by remember { mutableStateOf<WorkspaceOperationToken?>(null) }
    DisposableEffect(context) {
        onDispose { pendingDeparture?.replacement?.packagedPhoto?.close() }
    }
    var photoPickerToken by remember { mutableStateOf<WorkspaceOperationToken?>(null) }
    var stickerPickerToken by remember { mutableStateOf<WorkspaceOperationToken?>(null) }
    var hdrMergeToken by remember { mutableStateOf<WorkspaceOperationToken?>(null) }
    var focusStackToken by remember { mutableStateOf<WorkspaceOperationToken?>(null) }
    var focusMapToken by remember { mutableStateOf<WorkspaceOperationToken?>(null) }
    var panoramaToken by remember { mutableStateOf<WorkspaceOperationToken?>(null) }
    var panoramaPlacementToken by remember { mutableStateOf<WorkspaceOperationToken?>(null) }
    var dngPreviewToken by remember { mutableStateOf<WorkspaceOperationToken?>(null) }
    var optionsExpanded by remember { mutableStateOf(false) }
    var showPhotoHelp by remember { mutableStateOf(false) }
    var showPhotoReset by remember { mutableStateOf(false) }
    var tiffExportToken by remember { mutableStateOf<WorkspaceOperationToken?>(null) }
    var sizedPrecisionExportToken by remember(photoOwnerId) { mutableStateOf<WorkspaceOperationToken?>(null) }
    var hdrSdrExportToken by remember { mutableStateOf<WorkspaceOperationToken?>(null) }
    var hdrPqExportToken by remember { mutableStateOf<WorkspaceOperationToken?>(null) }
    var hdrMotionToken by remember { mutableStateOf<WorkspaceOperationToken?>(null) }
    var showPhotoDelete by remember { mutableStateOf(false) }
    var photoDeleteError by remember { mutableStateOf<String?>(null) }
    var photoToolsExpanded by remember { mutableStateOf(true) }
    var photoUiEpoch by remember { mutableStateOf(0L) }
    var photoRetryIntent by remember { mutableStateOf<ProjectSaveIntent?>(null) }
    var photoSaveRecoveryReason by remember { mutableStateOf<ProjectSaveFailure?>(null) }
    var photoSaveAs by remember { mutableStateOf(false) }
    var photoCollision by remember { mutableStateOf<NamedProjectRef?>(null) }
    var gestureEpoch by remember { mutableStateOf(0L) }
    var stickerSelectionGeneration by remember { mutableStateOf(0L) }
    var paragraphToolGeneration by remember { mutableStateOf(0L) }
    var drawToolGeneration by remember { mutableStateOf(0L) }
    var privacyToolGeneration by remember { mutableStateOf(0L) }
    var gestureViewStart by remember { mutableStateOf<Pair<Int, CreativeToolState>?>(null) }
    var gestureLookStart by remember { mutableStateOf<String?>(null) }
    lateinit var requestWorkspaceChange: (WorkspaceMode) -> Unit
    lateinit var requestDeparture: (PhotoDepartureKind, WorkspaceMode?, PhotoReplacement?) -> Unit
    lateinit var continueDeparture: () -> Unit
    lateinit var performPhotoSave: (ProjectSaveIntent) -> Unit
    var showSaveLook by remember { mutableStateOf(false) }
    var lookSaveToken by remember { mutableStateOf<WorkspaceOperationToken?>(null) }
    var lookSaveTarget by remember { mutableStateOf<SavedLooks.SaveTarget?>(null) }
    var lookSaveError by remember { mutableStateOf<String?>(null) }
    var writingLook by remember { mutableStateOf(false) }
    var showSaveProject by remember { mutableStateOf(false) }
    var projectSaveError by remember { mutableStateOf<String?>(null) }
    var showProjects by remember { mutableStateOf(false) }
    var draftName by remember { mutableStateOf("") }
    var selectedProject by remember { mutableStateOf<NamedProjectRef?>(null) }
    var savedLookLibrary by remember(context) { mutableStateOf(SavedLooks.snapshot(context)) }
    LaunchedEffect(context) {
        SavedLooks.revisions.collectLatest {
            savedLookLibrary = withContext(Dispatchers.IO) { SavedLooks.snapshot(context) }
        }
    }
    var savedProjects by remember { mutableStateOf(emptyList<SavedPhotoProjectMetadata>()) }

    if (registerCollageChildCloseState != null) {
        val settledCloseRevision = remember(photoExport) {
            {
                if (!busy && !photoExport.inProgress.value && !painting && !liveGesture &&
                    gestureStart == null && pendingDeparture == null && tileExit == null &&
                    !showTextDialog && !showSaveProject && !showSaveLook
                ) CollageChildRevision(photoOwnerId, contentRevision) else null
            }
        }
        DisposableEffect(registerCollageChildCloseState, settledCloseRevision) {
            registerCollageChildCloseState(settledCloseRevision)
            onDispose { registerCollageChildCloseState(null) }
        }
    }

    fun cancelDraft(): Boolean {
        if (tilePublishing()) return false
        val start = gestureStart ?: return false
        document = start
        gestureEpoch += 1
        gestureLookStart?.let { activeLook = it }
        gestureViewStart?.let { (privacy, tools) -> selectedPrivacy = privacy; creativeTools = tools }
        gestureViewStart = null
        gestureStart = null
        gestureLookStart = null
        painting = false
        currentInk = null
        previousInkErasePoint = null
        inkMove = null
        liveGesture = false
        return true
    }
    fun beginGesture() {
        if (gestureStart == null) {
            gestureStart = document
            gestureLookStart = activeLook
            gestureViewStart = selectedPrivacy to creativeTools
        }
    }

    fun commit(next: EditDocument): Boolean {
        if (tilePublishing() || cancelDraft()) return false
        val updated = PrivacyMath.retainAuthoringGeometry(document, next)
        history = history.checkpoint(document, updated)
        if (document != updated) contentRevision += 1
        document = updated
        gestureStart = null
        liveGesture = false
        return true
    }
    fun slide(next: EditDocument) {
        if (tilePublishing()) return
        beginGesture()
        document = PrivacyMath.retainAuthoringGeometry(document, next)
        liveGesture = true
        activeLook = "custom"
    }
    fun finishSlide() {
        if (tilePublishing()) return
        gestureStart?.let { beginning ->
            history = history.checkpoint(beginning, document)
            if (beginning != document) contentRevision += 1
        }
        gestureStart = null
        gestureLookStart = null
        gestureViewStart = null
        liveGesture = false
    }
    fun applyLook(key: String, grade: Grade) {
        if (commit(document.copy(grade = grade))) activeLook = key
    }

    fun installPreparedPhoto(
        photo: PreparedRegularPhoto,
        uri: Uri,
        restored: EditDocument?,
        establishBaseline: Boolean,
        restoringExport: Boolean = false,
        projectRef: NamedProjectRef? = null,
        restoredOwnerId: String? = null
    ) {
        val bitmap = photo.bitmap
        val dimensions = photo.dimensions
        val initialPreview = photo.preview
        photoOwnerId = restoredOwnerId ?: UUID.randomUUID().toString()
        contentRevision += 1
        activePhotoProject = projectRef
        sourceUri = uri
        original = bitmap
        precisionSource = photo.precision
        collageSourceIdentity = photo.sourceIdentity
        catalogIdentity = photo.catalogIdentity
        sourceSize = dimensions
        previewState.processed = initialPreview
        previewState.processedStamp = PreviewStamp(
            bitmap, restored?.takeIf { photo.precision != null || it.privacy.isNotEmpty() } ?: EditDocument()
        )
        previewState.beforeImage = bitmap
        previewState.precisionBefore = null
        previewState.beforeStamp = bitmap to PhotoGeometry.from(EditDocument())
        previewState.filterThumbs = emptyList()
        previewState.quickSource = null
        painting = false
        liveGesture = false
        val loadedDocument = restored ?: EditDocument()
        document = loadedDocument
        photoEntryDocument = if (restoringExport) EditDocument() else loadedDocument
        if (establishBaseline) {
            baselineUri = uri.toString()
            baselineDocument = if (restoringExport) EditDocument() else loadedDocument
        }
        history = EditHistory()
        gestureStart = null
        selectedPrivacy = 0
        selectedTab = EditTab.LOOKS
        creativeTools = CreativeToolState()
        dockMixerTarget = null
        dockDevelopTarget = null
        dockFrameControl = null
        dockCropAdjustment = null
        dockPrecisionControl = DevelopControl.EXPOSURE
        currentInk = null
        previousInkErasePoint = null
        inkMove = null
        showTextDialog = false
        activeLook = if (restored == null) "none" else "custom"
        chromeVisible = true
        compare = false
        zoom = 1f
        panX = 0f
        panY = 0f
        settledRegularViewport = null
        pendingRestoredViewport = null
        if (!restoringExport) {
            notice = if (restored == null) "Media opened" else "Project restored"
        }
    }

    fun verifyPhotoForPackage(): Boolean = recoverStandaloneRegular && onDoneCollagePhoto == null &&
        context.cacheDir.usableSpace >= 128L * 1024 * 1024

    fun departureOwned(pending: PhotoDeparture): Boolean =
        pending.token.ownerId == photoOwnerId && pending.token.contentRevision == contentRevision

    fun ownsPrecisionSourceProfileChoice(choice: PrecisionSourceProfileChoice): Boolean {
        val pending = pendingDeparture ?: return false
        val picker = when (choice.format) {
            RegularPrecisionFormat.PNG16 -> PhotoDepartureKind.PICK_PRECISION
            RegularPrecisionFormat.TIFF16 -> PhotoDepartureKind.PICK_TIFF
            else -> return false
        }
        return precisionSourceProfileChoice === choice && pending.kind == picker &&
            pending.token == choice.token && departureOwned(pending) &&
            workspaceNavigation.current == WorkspaceMode.PHOTO
    }

    fun ownsNamedOriginal(request: RegularNamedOriginalRequest): Boolean =
        namedOriginalRequest === request && pendingDeparture == request.departure &&
            departureOwned(request.departure) && selectedProject == request.project &&
            workspaceNavigation.current == WorkspaceMode.PHOTO

    fun loadPhoto(
        uri: Uri,
        restored: EditDocument? = null,
        establishBaseline: Boolean = tileEntryBaseline == null,
        restoringExport: Boolean = false,
        projectRef: NamedProjectRef? = null,
        restoredOwnerId: String? = null,
        beforePublish: () -> Boolean = { true },
        onLoaded: () -> Unit = {},
        precisionFormat: RegularPrecisionFormat? = null,
        expectedPrecision: RegularPrecisionSource.Identity? = null,
        expectedCollageSource: ProMaskSourceRef? = null,
        captureCollageSource: Boolean = false,
        expectedCatalog: CatalogMediaIdentity? = null,
        expectedCatalogAsset: RegularCatalog.SourceAsset? = null,
        packagedStickers: RegularStickerBitmaps? = null,
        onCatalogFailure: (String) -> Unit = {},
        onVerifiedSourceFailure: (() -> Unit)? = null,
        provisionalOriginalGrant: Boolean = false,
        beforePreparing: suspend () -> Boolean = { true },
        onPrecisionProfileRequired: ((RegularPrecisionSource.OpenResult.AssignmentRequired) -> Unit)? = null,
        onLoadFinished: () -> Unit = {},
        publish: suspend (PreparedRegularPhoto, loadIsCurrent: () -> Boolean, install: () -> Unit) -> Unit =
            { _, _, install -> install() }
    ) {
        val request = ++loadingToken
        val pickedDng = pendingDeparture?.takeIf {
            it.kind == PhotoDepartureKind.PICK_DNG && recoverStandaloneRegular &&
                precisionFormat == RegularPrecisionFormat.DNG && expectedPrecision == null && !restoringExport
        }
        scope.launch {
            operationBusy = true
            if (!restoringExport) notice = "Opening photo…"
            var unownedPhoto: PreparedRegularPhoto? = null
            var originalGrant: ProLinkGrantLeases.Lease? = null
            try {
                if (!beforePreparing()) return@launch
                if (provisionalOriginalGrant) {
                    withContext(Dispatchers.IO) { originalGrant = holdRegularOriginalGrant(resolver, uri) }
                } else {
                    try {
                        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: SecurityException) {
                        // Some pickers grant access only for this session.
                    }
                }
                val prepared = when {
                    onPrecisionProfileRequired != null -> {
                        val format = requireNotNull(precisionFormat)
                        when (val picked = openPrecisionForPicker(context, uri, format)) {
                            is RegularPrecisionSource.OpenResult.Opened ->
                                prepareDecodedPrecisionPhoto(context, picked.source, restored)
                            is RegularPrecisionSource.OpenResult.AssignmentRequired -> {
                                if (request == loadingToken && beforePublish()) onPrecisionProfileRequired(picked)
                                return@launch
                            }
                        }
                    }
                    precisionFormat != null -> {
                        if (expectedCatalog != null) {
                            if ((!precisionFormat.supportsWorkingProfile() && precisionFormat != RegularPrecisionFormat.DNG &&
                                    expectedCatalogAsset?.rawCamera?.format != precisionFormat) ||
                                expectedPrecision == null || expectedPrecision.sha256 != expectedCatalog.sha256 ||
                                expectedPrecision.byteLength != expectedCatalog.byteLength) {
                                throw IOException("The Catalog precision source identity is unavailable.")
                            }
                            if (precisionFormat == RegularPrecisionFormat.DNG) {
                                if (expectedCatalogAsset != null) {
                                    prepareCatalogDngPhoto(context, uri, restored, expectedPrecision, expectedCatalogAsset)
                                } else preparePrecisionPhoto(context, uri, restored, expectedPrecision, precisionFormat)
                            } else preparePrecisionPhoto(context, uri, restored, expectedPrecision, precisionFormat).also {
                                if (it.precision?.inputWorkingProfile()?.space != expectedCatalogAsset?.managedProfile) {
                                    it.discard()
                                    throw IOException("The Catalog ${precisionFormat.name} profile does not match the verified source.")
                                }
                            }
                        } else preparePrecisionPhoto(context, uri, restored, expectedPrecision, precisionFormat)
                    }
                    expectedCatalog != null -> prepareCatalogPhoto(context, uri, expectedCatalog, restored)
                    else -> {
                        val optionalProof = expectedCollageSource == null && !captureCollageSource && verifyPhotoForPackage()
                        prepareRegularPhoto(resolver, uri, restored,
                            verifiedContext = context.takeIf {
                                expectedCollageSource != null || captureCollageSource || optionalProof
                            },
                            expectedSource = expectedCollageSource,
                            stickers = packagedStickers ?: regularStickerBitmaps(context),
                            allowUnverifiedFallback = optionalProof)
                    }
                }
                unownedPhoto = prepared
                if (request != loadingToken || !beforePublish()) return@launch
                publish(prepared, { request == loadingToken }) {
                    originalGrant?.adopted()
                    installPreparedPhoto(prepared, uri, restored, establishBaseline, restoringExport,
                        projectRef, restoredOwnerId)
                    unownedPhoto = null
                    onLoaded()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                if (request == loadingToken) {
                    val message = "There is not enough memory to open this photo."
                    if (expectedCatalog != null && !restoringExport) onCatalogFailure(message) else notice = message
                }
            } catch (error: Exception) {
                if (request == loadingToken && expectedCatalog != null && !restoringExport) {
                    onCatalogFailure(error.message ?: "The catalog photo could not be opened.")
                } else if (request == loadingToken && unownedPhoto == null && onVerifiedSourceFailure != null) {
                    if (beforePublish()) onVerifiedSourceFailure()
                } else if (request == loadingToken && (!restoringExport || !exporting)) {
                    val sourceName = if (expectedPrecision == null && unownedPhoto == null) when (precisionFormat) {
                        RegularPrecisionFormat.DNG -> "DNG"
                        RegularPrecisionFormat.NIKON_D1H_NEF -> "Nikon D1H NEF"
                        RegularPrecisionFormat.NIKON_D2H_NEF -> "Nikon D2H NEF"
                        RegularPrecisionFormat.CANON_350D_CR2 -> "Canon EOS 350D CR2"
                        RegularPrecisionFormat.CANON_400D_CR2 -> "Canon EOS 400D CR2"
                        RegularPrecisionFormat.CANON_450D_CR2 -> "Canon EOS 450D CR2"
                        RegularPrecisionFormat.CANON_40D_CR2 -> "Canon EOS 40D CR2"
                        RegularPrecisionFormat.CANON_30D_CR2 -> "Canon EOS 30D CR2"
                        RegularPrecisionFormat.CANON_1000D_CR2 -> "Canon EOS 1000D CR2"
                        RegularPrecisionFormat.CANON_500D_CR2 -> "Canon 500D family CR2"
                        RegularPrecisionFormat.CANON_20D_CR2 -> "Canon EOS 20D CR2"
                        RegularPrecisionFormat.SONY_A7S_III_ARW -> "Sony A7S III ARW"
                        RegularPrecisionFormat.TIFF16 -> "TIFF"
                        else -> null
                    } else null
                    val pickedDngNotice = when ((error as? DngSensor.Unsupported)?.reason) {
                        DngSensor.Unsupported.Reason.CFA_LAYOUT ->
                            "This DNG has an unsupported CFA layout. Regular Develop requires rectangular 2 × 2 CFA. " +
                                "If the file contains a JPEG, use View DNG embedded preview. Your current work is unchanged."
                        DngSensor.Unsupported.Reason.OUTPUT_REFERRED_CALIBRATION ->
                            "This DNG uses output-referred color. Choose a scene-referred DNG for Regular Develop."
                        DngSensor.Unsupported.Reason.REQUIRED_OPCODE ->
                            "This DNG requires a RAW correction that Regular Develop does not support. " +
                                "Your current work is unchanged. " +
                                "Choose another DNG, or use View DNG embedded preview if the file contains a JPEG."
                        else -> null
                    }
                    notice = when {
                        pickedDngNotice != null && unownedPhoto == null && pickedDng != null &&
                            pendingDeparture === pickedDng && beforePublish() -> pickedDngNotice
                        sourceName != null -> "This $sourceName is unsupported or unreadable. Your current work is unchanged."
                        else -> "Could not open photo: " + (error.message ?: "file missing or permission revoked")
                    }
                }
            } finally {
                unownedPhoto?.discard()
                originalGrant?.let { lease ->
                    withContext(NonCancellable) { withContext(Dispatchers.IO) { lease.close() } }
                }
                onLoadFinished()
                if (request == loadingToken) {
                    operationBusy = false
                    if (namedOriginalRequest?.let(::ownsNamedOriginal) != true &&
                        precisionSourceProfileChoice?.let(::ownsPrecisionSourceProfileChoice) != true &&
                        pendingDeparture?.kind in listOf(PhotoDepartureKind.PICK_PHOTO,
                            PhotoDepartureKind.PICK_PRECISION, PhotoDepartureKind.PICK_HDR_PQ,
                            PhotoDepartureKind.PICK_DNG, PhotoDepartureKind.PICK_TIFF,
                            PhotoDepartureKind.PICK_NEF, PhotoDepartureKind.PICK_NIKON_D2H,
                            PhotoDepartureKind.PICK_CANON_350D, PhotoDepartureKind.PICK_CANON_400D, PhotoDepartureKind.PICK_CANON_450D,
                            PhotoDepartureKind.PICK_CANON_40D, PhotoDepartureKind.PICK_CANON_30D,
                            PhotoDepartureKind.PICK_CANON_1000D, PhotoDepartureKind.PICK_CANON_20D, PhotoDepartureKind.PICK_CANON_500D,
                            PhotoDepartureKind.PICK_SONY_A7S_III,
                            PhotoDepartureKind.MERGE_HDR, PhotoDepartureKind.STACK_FOCUS,
                            PhotoDepartureKind.STITCH_PANORAMA, PhotoDepartureKind.OPEN_PROJECT,
                            PhotoDepartureKind.REPLACE_PHOTO)) {
                        // Decode failure must not leave a continuation waiting for
                        // an unrelated later Save.
                        pendingDeparture = null
                    }
                }
            }
        }
    }

    fun chooseWorkspace(mode: WorkspaceMode) { requestWorkspaceChange(mode) }

    fun leaveWorkspace() {
        workspaceNavigation.commitBack()?.let { workspaceNavigation = it }
    }

    fun captureCollageTileApplyTarget(): CollageTileApplyTarget? = liveCollageEntry?.let { entry ->
        CollageTileApplyTarget(entry, CollageChildRevision(photoOwnerId, contentRevision),
            gestureEpoch, photoUiEpoch, sourceUri, collageSourceIdentity, document)
    }

    fun ownsCollageApplyTarget(target: CollageTileApplyTarget): Boolean =
        liveCollageEntry === target.entry && photoOwnerId == target.child.editorOwner &&
            contentRevision == target.child.revision && gestureEpoch == target.gestureEpoch &&
            photoUiEpoch == target.uiEpoch && sourceUri == target.uri &&
            collageSourceIdentity == target.source && document === target.edits

    fun ownsCollageApplyForeground(exit: CollageTileApplyAction.Exit?): Boolean =
        scope.isActive && chromeVisible && workspaceNavigation.current == WorkspaceMode.PHOTO &&
            tileExit === exit && !busy && !exporting && pendingDeparture == null && switchRequest == null &&
            !optionsExpanded && !showRegularExit && !showPhotoHelp && !showPhotoReset && !showPhotoDelete &&
            !showTextDialog && !showSaveProject && !showSaveLook && !showProjects && !showCatalog &&
            photoCollision == null && photoRetryIntent == null && stickerPickerToken == null &&
            !photoExport.dialogVisible && !photoExport.recoveryVisible

    fun finishCollageTile(action: CollageTileApplyAction) {
        val exit = action as? CollageTileApplyAction.Exit
        val target = action.target
        if (!ownsCollageApplyForeground(exit) || !ownsCollageApplyTarget(target) || cancelDraft()) return
        val entry = target.entry
        val uri = target.uri
        val source = target.source
        val edited = entry.copy(uri = uri?.toString() ?: entry.uri, edits = target.edits,
            sourceIdentity = if (uri == null) entry.sourceIdentity else source)
        val mode = exit?.workspace
        fun apply() {
            if (mode == null) onDoneCollagePhoto?.invoke(edited)
            else onRequestCollageWorkspace?.invoke(mode, edited)
        }

        tileExit = null
        if (edited == entry || uri == null || source == null) {
            apply()
            return
        }

        val check = CollageTileApplyCheck()
        val previousNotice = notice
        val checkingNotice = "Checking the tile source…"
        fun releaseCheck(): Boolean {
            if (tileApplyCheck !== check) return false
            tileApplyCheck = null
            operationBusy = false
            if (notice == checkingNotice) notice = previousNotice
            return true
        }

        tileApplyCheck = check
        notice = checkingNotice
        operationBusy = true
        // Queue verification so Back in this UI turn can retire the request before it applies.
        check.job = scope.launch(Dispatchers.Main) {
            try {
                val job = currentCoroutineContext()
                val failure = try {
                    runInterruptible(Dispatchers.IO) {
                        ProMaskSource.snapshot(context, uri, source) { job.ensureActive() }.close()
                    }
                    job.ensureActive()
                    null
                } catch (canceled: CancellationException) { throw canceled }
                catch (_: ProMaskSource.Changed) {
                    "The tile source changed. Your edits are still open."
                } catch (_: OutOfMemoryError) {
                    "Not enough memory to verify the tile source. Your edits are still open."
                } catch (_: Exception) {
                    "Could not verify the tile source. Your edits are still open."
                }
                if (!releaseCheck() || !ownsCollageApplyForeground(null) || !ownsCollageApplyTarget(target) ||
                    painting || liveGesture || gestureStart != null) return@launch
                if (failure == null) apply() else notice = failure
            } finally {
                releaseCheck()
            }
        }
    }

    fun isPhotoDirty(): Boolean {
        val tileEntry = tileEntryBaseline
        if (tileEntry != null) {
            val currentUri = sourceUri ?: return false
            return currentUri.toString() != tileEntry.uri || document != tileEntry.edits
        }
        val hasLinkedProChanges = nativeActive?.state?.let { active ->
            active.regular?.ownerId == photoOwnerId &&
                active.pro?.nativeOwnerKey() == proSession.nativeOwnerKey() &&
                proSession.isDirty(proDocument)
        } == true
        return sourceUri?.toString() != baselineUri || document != baselineDocument || hasLinkedProChanges
    }

    fun requestPhotoReplacement(candidate: PhotoReplacement) {
        requestDeparture(PhotoDepartureKind.REPLACE_PHOTO, null, candidate)
    }

    fun closeCurrentPhoto(recoveryResolved: Boolean = false) {
        if (!recoveryResolved && !photoExport.resolveNativeDraft(photoOwnerId)) {
            showRegularExit = true
            return
        }
        loadingToken += 1
        photoOwnerId = UUID.randomUUID().toString()
        contentRevision += 1
        activePhotoProject = null
        pendingDeparture = null
        precisionSourceProfileChoice = null
        sourceUri = null
        collageSourceIdentity = null
        original = null
        precisionSource = null
        catalogIdentity = null
        sourceSize = null
        previewState.processed = null
        previewState.processedStamp = null
        previewState.beforeImage = null
        previewState.precisionBefore = null
        previewState.beforeStamp = null
        previewState.filterThumbs = emptyList()
        previewState.quickSource = null
        document = EditDocument()
        baselineUri = null
        baselineDocument = EditDocument()
        photoEntryDocument = EditDocument()
        history = EditHistory()
        gestureStart = null
        liveGesture = false
        painting = false
        currentInk = null
        previousInkErasePoint = null
        inkMove = null
        chromeVisible = true
        selectedTab = EditTab.LOOKS
        activeLook = "none"
        selectedPrivacy = 0
        compare = false
        zoom = 1f
        panX = 0f
        panY = 0f
        notice = ""
        photoExport.closeDialog()
        showTextDialog = false
        showRegularExit = false
        tileExit = null
        showPhotoDelete = false
        photoPickerToken = null
        stickerPickerToken = null
        hdrMergeToken = null
        focusStackToken = null
        focusMapToken = null
        panoramaToken = null
        panoramaPlacementToken = null
        dngPreviewToken = null
        hdrSdrExportToken = null
        hdrPqExportToken = null
        hdrMotionToken = null
        photoUiEpoch += 1
        photoToolsExpanded = true
        closeAfterProjectSave = false
        replacement = null
        replacementAfterSave = false
        selectedProject = null
        creativeTools = CreativeToolState()
        dockMixerTarget = null
        dockDevelopTarget = null
        dockFrameControl = null
        dockCropAdjustment = null
        dockPrecisionControl = DevelopControl.EXPOSURE
    }

    fun requestTileBack() {
        tileApplyCheck?.let {
            tileApplyCheck = null
            operationBusy = false
            it.job?.cancel()
            notice = "Tile apply canceled. Your edits are still open."
            return
        }
        if (busy || exporting) {
            notice = if (exporting) "Finish or cancel the export before leaving this tile."
                else "Wait for the current photo operation to finish."
        } else if (cancelDraft()) {
            return
        } else if (!chromeVisible) {
            chromeVisible = true
        } else if (isPhotoDirty()) {
            tileExit = captureCollageTileApplyTarget()?.let { CollageTileApplyAction.Exit(it, workspace = null) }
        } else {
            onCancelCollagePhoto?.invoke()
        }
    }

    fun requestRegularBack() {
        requestDeparture(if (workspaceNavigation.previewBack() != null) PhotoDepartureKind.BACK
            else PhotoDepartureKind.CLOSE, null, null)
    }

    fun autoAdjust(
        tab: EditTab, owner: String, revision: Long, bitmap: Bitmap, captured: EditDocument,
        isMounted: () -> Boolean
    ) {
        val whiteBalance = tab == EditTab.COLOR
        val label = if (whiteBalance) "Auto white balance" else "Auto tone"
        val errorLabel = if (whiteBalance) "Auto WB" else label
        fun ownsResult() = isMounted() && photoOwnerId == owner && contentRevision == revision &&
            original === bitmap && document === captured && selectedTab == tab &&
            photoToolsExpanded && chromeVisible && workspaceNavigation.current == WorkspaceMode.PHOTO &&
            !exporting && !optionsExpanded && pendingDeparture == null && switchRequest == null &&
            !showCatalog && !showProjects && !showSaveProject && !showSaveLook && !showTextDialog &&
            tileExit == null && !showRegularExit && !showPhotoHelp && !showPhotoReset && !showPhotoDelete &&
            !photoExport.dialogVisible && !photoExport.recoveryVisible

        if (busy || !ownsResult() || cancelDraft()) return
        operationBusy = true
        scope.launch {
            try {
                val grade = withContext(Dispatchers.Default) {
                    if (whiteBalance) {
                        val correction = AutoEnhanceMath.whiteBalance(bitmap)
                        captured.grade.copy(temperature = correction.temperature, tint = correction.tint)
                    } else {
                        val correction = AutoEnhanceMath.autoTone(ImagePipeline.luminanceHistogram(bitmap))
                        captured.grade.copy(
                            exposure = correction.exposure, contrast = correction.contrast,
                            shadows = correction.shadows, highlights = correction.highlights
                        )
                    }
                }
                if (ownsResult() && commit(captured.copy(grade = grade))) {
                    activeLook = "custom"
                    notice = "$label applied"
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (error: Exception) {
                if (ownsResult()) notice = "$errorLabel failed: " + (error.message ?: "unknown error")
            } finally { operationBusy = false }
        }
    }

    fun autoPrecisionAdjust(source: RegularDevelopSource, whiteBalance: Boolean) {
        if (busy || exporting || precisionSource !== source || cancelDraft()) return
        val owner = photoOwnerId
        val revision = contentRevision
        val epoch = gestureEpoch
        val captured = document
        val label = if (whiteBalance) "Auto white balance" else "Auto tone"
        fun ownsResult() = photoOwnerId == owner && precisionSource === source && contentRevision == revision &&
            gestureEpoch == epoch && photoToolsExpanded && !exporting && pendingDeparture == null &&
            !showCatalog && workspaceNavigation.current == WorkspaceMode.PHOTO
        operationBusy = true
        scope.launch {
            try {
                val updated = withContext(Dispatchers.Default) {
                    val cancellation = currentCoroutineContext()
                    val checkActive = { cancellation.ensureActive() }
                    if (whiteBalance) {
                        val srgb = PrecisionTiff16.ColorSpace.SRGB
                        val profile = captured.precisionProfile
                        val unadjustedSrgb = if (profile.isNeutral) source.linearRows(srgb, checkActive) else {
                            val input = requireNotNull(source.inputWorkingProfile())
                            source.profiledRows(profile, checkActive).retarget(profile.working(input).space, srgb, checkActive)
                        }
                        val identity = source.identity
                        RegularPrecisionAutoWhiteBalance.estimateFromLinearSrgb(
                            identity.width, identity.height, unadjustedSrgb, checkActive
                        )?.let { captured.copy(precisionWhiteBalance = it) }
                    } else {
                        source.recommendAutoTone(captured, context.cacheDir, checkActive)?.let {
                            captured.copy(grade = captured.grade.copy(exposure = it.exposure), precisionTone = it.tone)
                        }
                    }
                }
                if (!ownsResult()) return@launch
                when {
                    updated == null -> notice = if (whiteBalance) "No reliable neutral areas found for auto white balance."
                        else "This photo has too little tone variation for auto tone."
                    updated == captured -> notice = if (whiteBalance && captured.precisionWhiteBalance.isNeutral)
                        "White balance already looks neutral." else "$label is already applied."
                    commit(updated) -> {
                        activeLook = "custom"
                        notice = "$label applied"
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (ownsResult()) notice = "$label could not read this photo. Your edits are kept."
            } finally {
                operationBusy = false
            }
        }
    }

    fun addPrivacy(kind: PrivacyKind) {
        if (cancelDraft()) return
        if (document.privacy.size >= PrivacyRaster.MAX_EDITS) {
            notice = "Maximum of twelve privacy layers per photo."
            return
        }
        val item = PrivacyEdit(kind = kind, strength = .75f,
            feather = if (kind == PrivacyKind.BLACK_BRUSH) .01f else .22f,
            brushSize = if (kind.usesBrush) .045f else .055f)
        selectedPrivacy = document.privacy.size
        commit(document.copy(privacy = document.privacy + item))
        zoom = 1f
        panX = 0f
        panY = 0f
        notice = if (kind.usesBrush) "Drag on the photo to paint."
            else "Drag the rectangle to position it."
    }

    fun removePrivacy() {
        if (cancelDraft()) return
        if (selectedPrivacy !in document.privacy.indices) return
        val updated = document.privacy.filterIndexed { i, _ -> i != selectedPrivacy }
        commit(document.copy(privacy = updated))
        selectedPrivacy = selectedPrivacy.coerceAtMost(updated.lastIndex).coerceAtLeast(0)
    }

    fun privacyStrokeEdit(clearAll: Boolean) {
        if (cancelDraft()) return
        val mark = document.privacy.getOrNull(selectedPrivacy) ?: return
        if (!mark.kind.usesBrush) return
        val strokes = if (clearAll) emptyList() else mark.strokes.dropLast(1)
        val updated = document.privacy.toMutableList()
        updated[selectedPrivacy] = mark.copy(strokes = strokes)
        commit(document.copy(privacy = updated))
    }

    fun authoringPoint(mark: PrivacyEdit, point: BrushPoint): BrushPoint {
        val input = original ?: return point
        return PrivacyMath.projection(input.width, input.height, document, mark)
            ?.toAuthoring(point) ?: point
    }

    fun movePrivacy(x: Float, y: Float) {
        val mark = document.privacy.getOrNull(selectedPrivacy) ?: return
        if (mark.kind.usesBrush) return
        val updated = document.privacy.toMutableList()
        val point = authoringPoint(mark, BrushPoint(x, y))
        updated[selectedPrivacy] = PrivacyMath.withCenter(mark, point.x, point.y)
        slide(document.copy(privacy = updated))
    }

    fun startPaint(viewPoint: BrushPoint) {
        if (tilePublishing() || selectedTab != EditTab.PRIVACY) return
        val mark = document.privacy.getOrNull(selectedPrivacy) ?: return
        if (!mark.kind.usesBrush) return
        val point = authoringPoint(mark, viewPoint)
        if (point.x !in 0f..1f || point.y !in 0f..1f) return
        if (mark.strokes.size >= 40 || mark.strokes.sumOf { it.points.size } >= 639) {
            notice = "Brush limit reached. Undo a stroke or add another brush."
            return
        }
        beginGesture()
        painting = true
        val updated = document.privacy.toMutableList()
        updated[selectedPrivacy] = mark.copy(strokes =
            mark.strokes + BrushStroke(listOf(point)))
        document = document.copy(privacy = updated)
    }

    fun continuePaint(viewPoint: BrushPoint) {
        if (!painting || gestureStart == null) return
        if (selectedTab != EditTab.PRIVACY) return
        val mark = document.privacy.getOrNull(selectedPrivacy) ?: return
        val last = mark.strokes.lastOrNull() ?: return
        val pointLimit = 640 - (mark.strokes.sumOf { it.points.size } - last.points.size)
        val point = authoringPoint(mark, viewPoint)
        if (point.x !in 0f..1f || point.y !in 0f..1f) return
        val previous = last.points.last()
        val dx = point.x - previous.x
        val dy = point.y - previous.y
        if (dx * dx + dy * dy < .000012f) return
        val updated = document.privacy.toMutableList()
        val points = if (last.points.size < pointLimit) last.points
            else last.points.filterIndexed { index, _ -> index % 2 == 0 && index < last.points.lastIndex }
        updated[selectedPrivacy] = mark.copy(strokes =
            mark.strokes.dropLast(1) + last.copy(points = points + point))
        document = document.copy(privacy = updated)
    }

    fun finishPaint() {
        if (!painting) return
        painting = false
        finishSlide()
    }

    fun cancelPaint() {
        if (!painting) return
        gestureStart?.let { document = it }
        painting = false
        gestureStart = null
        liveGesture = false
    }

    fun regularObjectIndices(tab: EditTab): IntRange = when (tab) {
        EditTab.TEXT -> document.creative.text.indices
        EditTab.SHAPES -> document.creative.shapes.indices
        EditTab.PRIVACY -> document.privacy.indices
        else -> IntRange.EMPTY
    }

    fun currentRegularObjectIndex(tab: EditTab): Int? {
        val indices = regularObjectIndices(tab)
        if (indices.isEmpty()) return null
        return when (tab) {
            EditTab.TEXT -> creativeTools.textIndex.coerceIn(indices)
            EditTab.SHAPES -> creativeTools.shapeIndex.coerceIn(indices)
            EditTab.PRIVACY -> selectedPrivacy.takeIf { it in indices }
            else -> null
        }
    }

    fun currentRegularViewport(): NativeRegularViewport {
        val limit = (zoom - 1f) / 2f
        val x = if (canvasViewportSize.width > 0) (panX / canvasViewportSize.width).coerceIn(-limit, limit) else 0f
        val y = if (canvasViewportSize.height > 0) (panY / canvasViewportSize.height).coerceIn(-limit, limit) else 0f
        val stickerId = if (selectedTab == EditTab.STICKERS) creativeTools.selectedSticker(document)?.id else null
        val draw = creativeTools.takeIf { selectedTab == EditTab.DRAW }?.let {
            val strokeMode = when {
                it.moveInk -> NativeRegularStrokeMode.MOVE
                it.transformInk -> NativeRegularStrokeMode.TRANSFORM
                else -> null
            }
            NativeRegularDrawState(it.inkColor, it.inkThickness, it.inkOpacity, it.erase, strokeMode)
        }
        val developTarget = if (selectedTab == EditTab.MIXER) {
            dockMixerTarget?.let { NativeRegularDevelopTarget.Mixer(it.band, it.index) }
        } else {
            when (val target = dockDevelopTarget?.takeIf { it.tab == selectedTab }) {
                is DevelopDockTarget.Slider -> NativeRegularDevelopTarget.Slider(target.name)
                is DevelopDockTarget.Curve -> NativeRegularDevelopTarget.Curve(target.channel, target.knot)
                null -> null
            }
        }
        return NativeRegularViewport(selectedTab.name, zoom, x, y, stickerId, currentRegularObjectIndex(selectedTab),
            draw, developTarget, dockCropAdjustment.takeIf { selectedTab == EditTab.CROP },
            precisionControl = dockPrecisionControl.takeIf { precisionSource != null && it != DevelopControl.EXPOSURE },
            frameControl = dockFrameControl.takeIf {
                it != RegularFrameControl.WIDTH && selectedTab == EditTab.FRAMES &&
                    precisionSource == null && document.creative.frame != null
            })
    }

    fun presentRegularStickerId(id: UUID?): UUID? =
        id?.takeIf { selected -> document.creative.stickers.any { it.id == selected } }

    fun resizeRegularViewport(size: IntSize) {
        if (size.width <= 0 || size.height <= 0) return
        if (size == canvasViewportSize && pendingRestoredViewport == null) return
        val view = pendingRestoredViewport ?: currentRegularViewport()
        canvasViewportSize = size
        if (recoverStandaloneRegular && onDoneCollagePhoto == null) {
            panX = view.panX * size.width
            panY = view.panY * size.height
        }
        pendingRestoredViewport = null
    }

    fun restoreRegularViewport(view: NativeRegularViewport, restoredRevision: Long) {
        selectedTab = EditTab.entries.firstOrNull { it.name == view.tool } ?: EditTab.LOOKS
        zoom = view.zoom
        val stickerId = if (selectedTab == EditTab.STICKERS) presentRegularStickerId(view.selectedStickerId) else null
        val objectIndex = view.selectedObjectIndex?.takeIf { it in regularObjectIndices(selectedTab) }
        creativeTools = creativeTools.copy(stickerId = stickerId)
        if (objectIndex != null) {
            when (selectedTab) {
                EditTab.TEXT -> creativeTools = creativeTools.copy(textIndex = objectIndex)
                EditTab.SHAPES -> creativeTools = creativeTools.copy(shapeIndex = objectIndex)
                EditTab.PRIVACY -> selectedPrivacy = objectIndex
                else -> Unit
            }
        }
        val draw = view.draw.takeIf { selectedTab == EditTab.DRAW }
        if (draw != null) {
            creativeTools = creativeTools.copy(inkColor = draw.color, inkThickness = draw.thickness,
                inkOpacity = draw.opacity, erase = draw.eraser,
                moveInk = draw.strokeMode == NativeRegularStrokeMode.MOVE,
                transformInk = draw.strokeMode == NativeRegularStrokeMode.TRANSFORM)
        }
        val target = view.developTarget
        dockMixerTarget = (target as? NativeRegularDevelopTarget.Mixer)?.takeIf { selectedTab == EditTab.MIXER }
            ?.let { MixerTarget(it.band, it.axis) }
        dockDevelopTarget = when (target) {
            is NativeRegularDevelopTarget.Slider ->
                runCatching { DevelopDockTarget.Slider(selectedTab, target.name) }.getOrNull()
            is NativeRegularDevelopTarget.Curve -> target.takeIf { selectedTab == EditTab.CURVES }
                ?.let { DevelopDockTarget.Curve(it.channel, it.knot) }
            else -> null
        }
        dockCropAdjustment = view.cropAdjustment.takeIf { selectedTab == EditTab.CROP }
        dockFrameControl = view.frameControl.takeIf {
            selectedTab == EditTab.FRAMES && precisionSource == null && document.creative.frame != null
        }
        val restored = view.copy(tool = selectedTab.name, selectedStickerId = stickerId,
            selectedObjectIndex = objectIndex, draw = draw,
            developTarget = target.takeIf { dockMixerTarget != null || dockDevelopTarget != null },
            cropAdjustment = dockCropAdjustment,
            precisionControl = view.precisionControl.takeIf { precisionSource != null },
            frameControl = dockFrameControl)
        dockPrecisionControl = restored.precisionControl ?: DevelopControl.EXPOSURE
        settledRegularViewport = RegularViewportCheckpoint(restored, restoredRevision.takeIf { objectIndex != null })
        pendingRestoredViewport = restored
        resizeRegularViewport(canvasViewportSize)
    }

    fun transformPhoto(pinch: Float, translation: Offset, width: Float, height: Float) {
        zoom = (zoom * pinch).coerceIn(1f, NativeRegularViewport.MAX_ZOOM)
        val maxX = width * (zoom - 1f) / 2f
        val maxY = height * (zoom - 1f) / 2f
        panX = (panX + translation.x).coerceIn(-maxX, maxX)
        panY = (panY + translation.y).coerceIn(-maxY, maxY)
    }

    var recoveredPhotoHandled by remember(photoExport.initialRecoveryId) { mutableStateOf(false) }
    LaunchedEffect(photoExport.initialRecoveryId, workspaceNavigation.current, nativeReady) {
        if (!nativeReady || nativeCatalog?.route != null || photoExport.initialRecoveryId == null ||
            workspaceNavigation.current != WorkspaceMode.PHOTO || recoveredPhotoHandled
        ) return@LaunchedEffect
        recoveredPhotoHandled = true
        if (sourceUri != null || !photoExport.nativeRecoveryExpected) return@LaunchedEffect
        val request = photoExport.recoveredRequest
        if (request != null) {
            loadPhoto(request.source, request.edits, restoringExport = true,
                restoredOwnerId = photoExport.recoveredOwnerId, expectedPrecision = request.precision,
                precisionFormat = request.precision?.let { request.precisionFormat },
                expectedCatalog = request.catalogIdentity)
        } else {
            notice = "The previous export recipe could not be restored."
        }
    }
    fun openPicker() {
        requestDeparture(PhotoDepartureKind.PICK_PHOTO, null, null)
    }
    fun closeLookSave() {
        showSaveLook = false
        lookSaveToken = null
        lookSaveTarget = null
        lookSaveError = null
    }
    fun saveLook() {
        if (writingLook || cancelDraft()) return
        draftName = ""
        lookSaveError = null
        lookSaveTarget = null
        lookSaveToken = WorkspaceOperationToken(photoOwnerId, contentRevision)
        showSaveLook = true
    }
    fun publishLook(token: WorkspaceOperationToken, name: String, target: SavedLooks.SaveTarget?) {
        if (!showSaveLook || writingLook || lookSaveToken !== token || lookSaveTarget !== target) return
        if (token.ownerId != photoOwnerId || token.contentRevision != contentRevision || name != draftName) {
            lookSaveTarget = null
            lookSaveError = "The photo changed. Open Save my look again to save its current settings."
            return
        }
        val grade = document.grade
        writingLook = true
        scope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) {
                    if (target == null) SavedLooks.save(context, name, grade)
                    else SavedLooks.replace(context, target, grade)
                }
                if (lookSaveToken !== token) return@launch
                when (outcome) {
                    SavedLooks.SaveResult.Saved -> {
                        savedLookLibrary = SavedLooks.snapshot(context)
                        closeLookSave()
                        notice = if (target == null) "Custom look saved" else "Custom look replaced"
                    }
                    is SavedLooks.SaveResult.Conflict -> lookSaveTarget = outcome.target
                    else -> {
                        lookSaveTarget = null
                        lookSaveError = when (outcome) {
                            SavedLooks.SaveResult.InvalidName -> "Enter a valid look name."
                            SavedLooks.SaveResult.Full -> "The twenty-look library is full. Use an existing name to replace that look."
                            SavedLooks.SaveResult.AmbiguousName -> "Several looks use this name. Enter the exact existing name or choose a new one."
                            SavedLooks.SaveResult.Stale -> "The saved look changed. Review its name and try again."
                            SavedLooks.SaveResult.Storage -> "Could not save the look. Try again."
                            else -> error("Unexpected look save result.")
                        }
                    }
                }
            } finally {
                writingLook = false
            }
        }
    }
    fun saveProject(saveAs: Boolean = false) {
        if (busy || exporting || cancelDraft()) return
        projectSaveError = null
        photoSaveAs = saveAs
        photoCollision = null
        val active = activePhotoProject
        if (!saveAs && active != null) performPhotoSave(ProjectSaveIntent.Update(active))
        else {
            draftName = ""
            showSaveProject = true
        }
    }
    fun openProjects() {
        requestDeparture(PhotoDepartureKind.OPEN_PROJECT, null, null)
    }

    fun applyInkErase(point: BrushPoint) {
        val image = previewState.beforeImage ?: original
        val aspect = image?.let { it.width.toFloat() / it.height } ?: 1f
        val result = InkMath.eraseBounded(document.creative.strokes, point.x, point.y,
            creativeTools.inkThickness, aspect, previousInkErasePoint)
        if (result.capacityExceeded) {
            // A later sample can overflow after earlier valid cuts. Reject the
            // whole gesture before history or persistence can accept a prefix.
            gestureStart?.let { document = it }
            currentInk = null
            previousInkErasePoint = null
            inkMove = null
            painting = false
            gestureStart = null
            liveGesture = false
            chromeVisible = true
            notice = "Erasing would exceed the drawing limit. Your drawing is unchanged."
        } else {
            if (result.strokes != document.creative.strokes) {
                document = document.copy(creative = document.creative.withErasedStrokes(result))
            }
            previousInkErasePoint = point
        }
    }

    fun startInk(point: BrushPoint) {
        if (tilePublishing() || selectedTab != EditTab.DRAW || creativeTools.transformInk) return
        if (creativeTools.moveInk) {
            val image = previewState.beforeImage ?: original
            val aspect = image?.let { it.width.toFloat() / it.height } ?: 1f
            val selected = InkMath.beginMove(document.creative.strokes, point, aspect) ?: return
            beginGesture()
            inkMove = selected
            painting = true
            return
        }
        if (!creativeTools.erase &&
            document.creative.strokes.size >= CreativeRaster.MAX_INK) {
            notice = "Drawing layer limit reached. Clear some strokes first."
            return
        }
        beginGesture()
        painting = true
        previousInkErasePoint = null
        if (creativeTools.erase) {
            applyInkErase(point)
        } else {
            currentInk = InkStroke(listOf(point), creativeTools.inkColor,
                creativeTools.inkThickness, creativeTools.inkOpacity)
        }
    }

    fun continueInk(point: BrushPoint) {
        if (!painting || selectedTab != EditTab.DRAW) return
        val moving = inkMove
        if (moving != null) {
            val strokes = document.creative.strokes
            val translated = moving.at(point)
            if (translated != strokes[moving.index]) {
                val updated = strokes.toMutableList()
                updated[moving.index] = translated
                document = document.copy(creative = document.creative.withStrokes(updated))
            }
        } else if (creativeTools.erase) {
            applyInkErase(point)
        } else {
            val ink = currentInk ?: return
            val image = previewState.beforeImage ?: original
            val aspect = image?.let { it.width.toFloat() / it.height } ?: 1f
            currentInk = ink.copy(points = ProStrokeSampling.append(ink.points, point, aspect))
        }
    }

    fun finishInk() {
        if (!painting) return
        if (selectedTab == EditTab.DRAW && !creativeTools.erase && inkMove == null) {
            val ink = currentInk
            if (ink != null && ink.points.isNotEmpty()) {
                document = document.copy(creative = document.creative.appendInk(ink))
            }
        }
        currentInk = null
        previousInkErasePoint = null
        inkMove = null
        painting = false
        finishSlide()
    }

    fun cancelInk() {
        if (!painting) return
        gestureStart?.let { document = it }
        currentInk = null
        previousInkErasePoint = null
        inkMove = null
        painting = false
        gestureStart = null
        liveGesture = false
    }

    fun editWords(newLayer: Boolean) {
        if (cancelDraft()) return
        if (!newLayer && document.creative.text.getOrNull(creativeTools.textIndex) == null) return
        editingTextIndex = if (newLayer) -1 else creativeTools.textIndex
        textDraft = if (newLayer) "" else document.creative.text[editingTextIndex].content
        showTextDialog = true
    }

    fun saveWords() {
        val text = textDraft.take(500)
        if (text.isBlank()) return
        val layers = document.creative.text.toMutableList()
        if (editingTextIndex >= 0 && editingTextIndex in layers.indices) {
            layers[editingTextIndex] = layers[editingTextIndex].copy(content = text)
            creativeTools = creativeTools.copy(textIndex = editingTextIndex)
        } else if (layers.size < CreativeRaster.MAX_TEXT) {
            layers.add(TextOverlay(content = text))
            creativeTools = creativeTools.copy(textIndex = layers.lastIndex)
        } else {
            notice = "Maximum number of text objects reached."
            return
        }
        commit(document.copy(creative = document.creative.copy(text = layers)))
        showTextDialog = false
    }

    fun moveCreative(x: Float, y: Float, w: Float, h: Float) {
        if (selectedTab == EditTab.TEXT) {
            val index = creativeTools.textIndex
            val layer = document.creative.text.getOrNull(index) ?: return
            val copy = document.creative.text.toMutableList()
            copy[index] = layer.copy(x = x, y = y, width = w, height = h)
            slide(document.copy(creative = document.creative.copy(text = copy)))
        } else if (selectedTab == EditTab.SHAPES) {
            val index = creativeTools.shapeIndex
            val layer = document.creative.shapes.getOrNull(index) ?: return
            val copy = document.creative.shapes.toMutableList()
            copy[index] = layer.copy(x = x, y = y, width = w, height = h)
            slide(document.copy(creative = document.creative.copy(shapes = copy)))
        }
    }

    fun openStickerBrowser() {
        if (original == null || precisionSource != null || selectedTab != EditTab.STICKERS ||
            busy || exporting || pendingDeparture != null || cancelDraft()) return
        stickerPickerToken = WorkspaceOperationToken(photoOwnerId, contentRevision)
    }

    fun currentLensCalibrationTarget(): RegularLensProfileTarget? {
        val source = precisionSource ?: return null
        if (!source.format.supportsLensCalibration() || pendingDeparture != null || busy || exporting ||
            gestureStart != null || showCatalog || workspaceNavigation.current != WorkspaceMode.PHOTO) return null
        return RegularLensProfileTarget(photoOwnerId, contentRevision, gestureEpoch, source.identity, document)
    }

    fun beginStickerCanvasEdit(id: UUID): StickerCanvasEdit? {
        if (selectedTab != EditTab.STICKERS || creativeTools.selectedSticker(document)?.id != id ||
            gestureStart != null || busy || exporting || pendingDeparture != null ||
            workspaceNavigation.current != WorkspaceMode.PHOTO) return null
        val originalDocument = document
        val index = originalDocument.creative.stickers.indexOfFirst { it.id == id }
        if (index < 0) return null
        val capturedOwner = photoOwnerId
        val capturedRevision = contentRevision
        val capturedEpoch = gestureEpoch
        var ownedDraft: EditDocument? = null

        fun stillOwnsEdit(): Boolean {
            val draft = ownedDraft
            return photoOwnerId == capturedOwner && contentRevision == capturedRevision &&
                gestureEpoch == capturedEpoch && workspaceNavigation.current == WorkspaceMode.PHOTO &&
                selectedTab == EditTab.STICKERS && creativeTools.selectedSticker(document)?.id == id &&
                (if (draft == null) gestureStart == null && document === originalDocument
                else gestureStart === originalDocument && document === draft)
        }

        return StickerCanvasEdit(
            update = { transformed ->
                if (transformed.id == id && stillOwnsEdit() && !busy && !exporting && pendingDeparture == null) {
                    val layers = document.creative.stickers
                    if (transformed != layers[index]) {
                        val updated = layers.toMutableList().apply { this[index] = transformed }
                        slide(document.copy(creative = document.creative.copy(stickers = updated)))
                        ownedDraft = document
                    }
                }
            },
            finish = { canceled ->
                if (ownedDraft != null && stillOwnsEdit()) {
                    if (canceled || busy || exporting || pendingDeparture != null) cancelDraft() else finishSlide()
                }
            }
        )
    }

    fun moveCrop(frame: CropFrame) {
        if (tilePublishing()) return
        beginGesture()
        document = PrivacyMath.retainAuthoringGeometry(document, document.copy(
            crop = if (document.crop == CropRatio.ORIGINAL) CropRatio.FREE else document.crop,
            cropFrame = frame,
            cropFrameRatioLocked = document.crop.ratio != null &&
                (document.cropFrameRatioLocked || document.cropFrame == null)
        ))
    }

    fun cancelCrop() {
        if (tilePublishing()) return
        gestureStart?.let { document = it }
        gestureStart = null
        liveGesture = false
    }


    fun dismissDraftOriginal(request: RegularDraftOriginalRequest) {
        if (draftOriginalRequest !== request) return
        draftOriginalRequest = null
        draftOriginalPicker = null
        nativeOpenError = null
    }

    fun clearNamedOriginal() {
        if (namedOriginalRequest == null && catalogNamedOriginal == null) return
        namedOriginalRequest = null
        namedOriginalPicker = null
        catalogNamedOriginal = null
        nativeOpenError = null
    }

    fun cancelDeparture() {
        clearNamedOriginal()
        draftOriginalRequest?.let(::dismissDraftOriginal)
        pendingDeparture?.replacement?.packagedPhoto?.close()
        photoPackageTransfer = null
        photoPackageChoice = null
        photoUiEpoch += 1
        photoRetryIntent = null
        photoSaveRecoveryReason = null
        pendingDeparture = null
        precisionSourceProfileChoice = null
        photoPickerToken = null
        stickerPickerToken = null
        hdrMergeToken = null
        focusStackToken = null
        focusMapToken = null
        panoramaToken = null
        panoramaPlacementToken = null
        dngPreviewToken = null
        hdrSdrExportToken = null
        hdrPqExportToken = null
        hdrMotionToken = null
        showRegularExit = false
        showSaveProject = false
        showProjects = false
        photoCollision = null
    }

    fun commitDiscard(pending: PhotoDeparture, recoveryResolved: Boolean = false): Boolean {
        if (!pending.discard) return true
        if (!recoveryResolved && !photoExport.resolveNativeDraft(photoOwnerId)) {
            showRegularExit = true
            return false
        }
        document = baselineDocument
        history = EditHistory()
        gestureStart = null
        liveGesture = false
        currentInk = null
        previousInkErasePoint = null
        inkMove = null
        activeLook = "custom"
        contentRevision += 1
        return true
    }

    fun isStandaloneRegular(state: NativeWorkState): Boolean =
        recoverStandaloneRegular && state.mode == NativeWorkMode.REGULAR && state.regular != null &&
            state.link == null && state.pro == null

    fun standaloneRegularRoot(owner: String = photoOwnerId): NativeWorkLoaded? =
        nativeActive?.takeIf { isStandaloneRegular(it.state) && it.state.regular?.ownerId == owner }

    fun protectCurrentCatalogPrecision(): Boolean =
        precisionSource?.format?.let {
            it.supportsWorkingProfile() || it == RegularPrecisionFormat.DNG ||
                RegularRawCameraCapability.forFormat(it) != null
        } == true &&
            standaloneRegularRoot()?.state?.regular?.sourceId?.startsWith(CATALOG_SOURCE_PREFIX) == true

    fun currentLayeredExportParent(): NativeRevisionRef? {
        val work = nativeActive?.state ?: return null
        if (work.regular?.ownerId != photoOwnerId) return null
        return work.link?.takeIf { it.isLayeredPrecision }?.derivative
            ?.takeIf { it.uri == sourceUri }?.parent
    }

    suspend fun readNativeCatalogForTransition(): NativeWorkResult<NativeWorkCatalog> {
        // A standalone checkpoint already publishing can complete before this
        // action takes its catalog revision. Busy/switch ownership blocks later checkpoints.
        return if (workspaceNavigation.current == WorkspaceMode.PRO || standaloneRegularRoot() != null) {
            standaloneRegularWriter.withLock { nativeStore.recover() }
        } else nativeStore.recover()
    }

    fun suppressPhotoRestoreRecords(owner: String): List<PendingExport>? = try {
        startupJournal.suppressNativeRestores(listOf(ExportWorkspace.PHOTO to owner))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    suspend fun suppressStandalonePhotoRestore(owner: String): Boolean {
        val suppressed = withContext(Dispatchers.IO) { suppressPhotoRestoreRecords(owner) } ?: return false
        photoExport.adoptNativeDisposition(suppressed)
        return true
    }

    suspend fun reconcileRetiredProExport(retiredOwners: Set<String>) {
        if (retiredOwners.isEmpty()) return
        withContext(Dispatchers.IO) {
            try {
                val owner = startupJournal.read(ExportWorkspace.PRO)
                    ?.takeIf { it.restoreNativeDraft }?.let { it.nativeOwnerId ?: it.id }
                if (owner != null && owner in retiredOwners) {
                    startupJournal.suppressNativeRestores(listOf(ExportWorkspace.PRO to owner))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The native catalog still forbids restoration; the frozen export remains available.
            }
        }
    }

    suspend fun commitStandaloneRoot(
        expectedRootId: String?,
        stillOwned: () -> Boolean,
        write: suspend (NativeWorkCatalog) -> NativeWorkResult<NativeWorkCatalog>,
        onCommitted: (NativeWorkCatalog) -> Unit
    ): NativeWorkFailure? = standaloneRegularWriter.withLock {
        if (!stillOwned()) return@withLock NativeWorkFailure.STALE
        val catalog = when (val stored = nativeStore.recover()) {
            is NativeWorkResult.Ok -> stored.value
            is NativeWorkResult.Failed -> return@withLock stored.reason
        }
        // A vacant catalog is only admissible for first publication. A newer
        // checkpoint of the same root can precede a transition, but another root cannot.
        if (catalog.active?.ref?.id != expectedRootId || !stillOwned()) return@withLock NativeWorkFailure.STALE
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
            // Once submitted, deliver the verified outcome to this host before
            // releasing ownership of its bitmap or allowing another writer.
            when (val result = write(catalog)) {
                is NativeWorkResult.Failed -> result.reason
                is NativeWorkResult.Ok -> {
                    nativeCatalog = result.value
                    onCommitted(result.value)
                    null
                }
            }
        }
    }

    fun openPreparedPhoto(candidate: PhotoReplacement, reconnect: RegularNamedOriginalRequest? = null) {
        val hdrMerge = candidate.hdrMerge
        val focusStack = candidate.focusStack
        val panorama = candidate.panorama
        val packaged = candidate.packagedPhoto
        fun discardUnsubmittedComposite() {
            packaged?.close()
            hdrMerge?.discard()
            focusStack?.discard()
            panorama?.discard()
        }
        val pending = pendingDeparture ?: run { discardUnsubmittedComposite(); return }
        if (!departureOwned(pending)) {
            discardUnsubmittedComposite()
            cancelDeparture()
            return
        }
        val verifiedNamed = candidate.projectRef.takeIf { candidate.ordinaryOriginalProof != null }
        fun ownsDeparture() = pendingDeparture == pending && departureOwned(pending) &&
            (verifiedNamed == null || selectedProject == verifiedNamed) &&
            (reconnect == null || ownsNamedOriginal(reconnect))
        suspend fun namedVersionUnchanged(): Boolean = verifiedNamed == null || withContext(Dispatchers.IO) {
            ProjectStore.loadNamed(context, verifiedNamed) != null
        }
        val catalogOpen = candidate.catalogOpen
        val reblendPrior = candidate.reblendPrior
        val hdrMotionRevision = hdrMerge?.revisedRecipe != null
        val focusRevision = focusStack?.revisedRecipe != null
        val compositeRevision = hdrMotionRevision || focusRevision || panorama?.reblendInputs != null
        fun finishOpen() {
            clearNamedOriginal()
            pendingDeparture = null
            precisionSourceProfileChoice = null
            showRegularExit = false
            showProjects = false
            if (catalogOpen != null) showCatalog = false
            if (reconnect != null) notice = "Original relinked. Saved project opened."
            if (reblendPrior != null) notice = when {
                hdrMotionRevision -> "Revised HDR copy opened. Previous HDR merge kept in working drafts."
                focusRevision -> "Revised focus copy opened. Previous focus stack kept in working drafts."
                else -> "Revised panorama opened. Previous panorama kept in working drafts."
            }
        }
        fun reportOpenFailure(message: String) {
            if (catalogOpen != null) catalogStatus = message else nativeOpenError = message
        }

        val outgoing = standaloneRegularRoot()
        if (reblendPrior != null && (outgoing?.ref?.id != reblendPrior.id ||
            reblendPrior.regular?.ownerId != pending.token.ownerId ||
            reblendPrior.regular?.contentRevision != pending.token.contentRevision ||
            reblendPrior.regular?.document != candidate.edits || !compositeRevision)) {
            discardUnsubmittedComposite()
            cancelDeparture()
            reportOpenFailure(when {
                hdrMotionRevision -> "This HDR merge changed. Open Motion protection again."
                focusRevision -> "This focus stack changed. Open its source map again."
                else -> "This panorama changed. Reopen placement before reblending."
            })
            return
        }
        val legacyExportOwner = sourceUri != null && photoExport.initialRecoveryId != null &&
            photoOwnerId == photoExport.recoveredOwnerId
        val knownVacant = nativeActive == null &&
            (nativeCatalog?.let { it.active == null } ?: !needsNativeRestore)
        val standaloneOpen = recoverStandaloneRegular && tileEntryBaseline == null && onDoneCollagePhoto == null &&
            (outgoing != null || knownVacant && !legacyExportOwner)
        if (!standaloneOpen) {
            if (reconnect != null) {
                cancelDeparture()
                reportOpenFailure("The current photo changed. Open the saved project again.")
                return
            }
            if (packaged != null) {
                cancelDeparture()
                notice = "Open a photo package from the standalone Regular workspace."
                return
            }
            if (catalogOpen != null) {
                cancelDeparture()
                catalogStatus = "Open catalog photos from the standalone Regular workspace."
                return
            }
            if (candidate.precisionFormat != null) {
                discardUnsubmittedComposite()
                cancelDeparture()
                notice = "Open precision photos from the standalone Regular workspace."
                return
            }
            loadPhoto(candidate.uri, candidate.edits, establishBaseline = true,
                projectRef = candidate.projectRef,
                expectedCollageSource = candidate.ordinaryOriginalProof,
                captureCollageSource = initialCollagePhoto != null,
                beforePublish = {
                    ownsDeparture() && (!pending.discard || photoExport.resolveNativeDraft(photoOwnerId))
                }, onLoaded = ::finishOpen)
            return
        }

        val owner = UUID.randomUUID().toString()
        val initialDocument = candidate.edits ?: EditDocument()
        val inspectSourceProfile = candidate.assignedPrecisionSource == null && when (pending.kind) {
            PhotoDepartureKind.PICK_PRECISION -> candidate.precisionFormat == RegularPrecisionFormat.PNG16
            PhotoDepartureKind.PICK_TIFF -> candidate.precisionFormat == RegularPrecisionFormat.TIFF16
            else -> false
        }
        var packageInstallation = false
        var compositePublicationSubmitted = false
        loadPhoto(candidate.uri, candidate.edits, establishBaseline = true,
            projectRef = candidate.projectRef, restoredOwnerId = owner,
            beforePublish = ::ownsDeparture, onLoaded = ::finishOpen,
            precisionFormat = candidate.precisionFormat,
            expectedPrecision = candidate.assignedPrecisionSource ?: packaged?.precision ?: hdrMerge?.identity
                ?: focusStack?.identity ?: panorama?.identity ?: catalogOpen?.source?.precisionIdentity(),
            expectedCollageSource = candidate.ordinaryOriginalProof ?: packaged?.takeIf { it.precision == null }?.let {
                ProMaskSourceRef(it.original.sha, it.original.bytes, ProPixelSize(it.recipe.width, it.recipe.height))
            },
            expectedCatalog = catalogOpen?.source?.mediaIdentity(),
            expectedCatalogAsset = catalogOpen?.source,
            packagedStickers = packaged?.previewStickers(context),
            onCatalogFailure = { catalogStatus = it },
            onVerifiedSourceFailure = if (verifiedNamed == null) null else { ->
                if (reconnect == null) namedOriginalRequest = RegularNamedOriginalRequest(candidate, pending)
                nativeOpenError = if (reconnect == null) null
                    else "The file could not be verified as the exact original. Your photo is unchanged."
                notice = ""
            },
            provisionalOriginalGrant = reconnect != null,
            beforePreparing = {
                if (reconnect != null && (!ownsDeparture() || !namedVersionUnchanged() || !ownsDeparture())) {
                    if (ownsDeparture()) {
                        cancelDeparture()
                        reportOpenFailure("This saved project changed. Open it again. Your photo is unchanged.")
                    }
                    false
                } else {
                    packageInstallation = packaged?.beginInstallation() == true
                    packaged == null || packageInstallation
                }
            },
            onPrecisionProfileRequired = if (inspectSourceProfile) { untagged ->
                if (workspaceNavigation.current == WorkspaceMode.PHOTO) {
                    precisionSourceProfileChoice = PrecisionSourceProfileChoice(
                        pending.token, candidate.uri, requireNotNull(candidate.precisionFormat), untagged
                    )
                    notice = ""
                }
            } else null,
            onLoadFinished = {
                if (packageInstallation) packaged?.finishInstallation()
                if (!compositePublicationSubmitted) discardUnsubmittedComposite()
            },
            publish = publication@{ photo, loadIsCurrent, install ->
                if (packaged != null && photo.dimensions != (packaged.recipe.width to packaged.recipe.height)) {
                    reportOpenFailure("The photo package's original geometry could not be verified.")
                    return@publication
                }
                val regular = packaged?.recipe?.nativeState(owner, candidate.uri, contentRevision + 1, packaged.precision)
                    ?: NativeRegularState(
                    ownerId = owner,
                    sourceId = catalogOpen?.let { CATALOG_SOURCE_PREFIX + it.source.id } ?: owner,
                    sourceRevision = 0L,
                    contentRevision = contentRevision + 1L,
                    uri = candidate.uri,
                    document = initialDocument,
                    entry = initialDocument,
                    clean = initialDocument,
                    reset = EditDocument(),
                    history = EditHistory(),
                    savedRef = candidate.projectRef,
                    precision = photo.precision?.identity,
                    precisionFormat = photo.precision?.format ?: RegularPrecisionFormat.PNG16,
                    ordinaryOriginalProof = photo.sourceIdentity.takeIf {
                        photo.precision == null &&
                            (pending.kind == PhotoDepartureKind.PICK_PHOTO || verifiedNamed != null)
                    }
                )
                val next = NativeWorkState(owner, NativeWorkMode.REGULAR, regular, pro = null, link = null)
                val staged = when (val result = nativeStore.prepare(next)) {
                    is NativeWorkResult.Ok -> result.value
                    is NativeWorkResult.Failed -> {
                        if (loadIsCurrent() && ownsDeparture()) reportOpenFailure(nativeWorkMessage(result.reason))
                        return@publication
                    }
                }
                var parked: NativeWorkPrepared? = null
                try {
                    if (reblendPrior != null) {
                        when (val result = nativeStore.prepare(reblendPrior)) {
                            is NativeWorkResult.Ok -> parked = result.value
                            is NativeWorkResult.Failed -> {
                                if (loadIsCurrent() && ownsDeparture()) reportOpenFailure(nativeWorkMessage(result.reason))
                                return@publication
                            }
                        }
                    }
                    beforeNativeOpenPublication()
                    fun stillOwned() = loadIsCurrent() && ownsDeparture() &&
                        workspaceNavigation.current == WorkspaceMode.PHOTO
                    if (parked != null) {
                        if (!stillOwned()) return@publication
                        try {
                            when {
                                hdrMotionRevision -> verifyHdrMotionRevision(context, requireNotNull(hdrMerge))
                                focusRevision -> verifyFocusRegionRevision(context, requireNotNull(focusStack))
                                else -> verifyPanoramaReblend(context, requireNotNull(panorama))
                            }
                        } catch (canceled: CancellationException) {
                            throw canceled
                        } catch (_: Exception) {
                            if (stillOwned()) reportOpenFailure(when {
                                hdrMotionRevision -> "A retained HDR bracket changed or became unavailable. Your HDR merge is unchanged."
                                focusRevision -> "A retained focus photo changed or became unavailable. Your focus stack is unchanged."
                                else -> "A retained panorama shot changed or became unavailable. Your panorama is unchanged."
                            })
                            return@publication
                        }
                    }
                    if (packaged != null) {
                        if (!stillOwned()) return@publication
                        try {
                            withContext(Dispatchers.IO) { packaged.prepareAdoption() }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            if (stillOwned()) reportOpenFailure("Could not keep the photo package's exact custom artwork.")
                            return@publication
                        }
                    }
                    var catalogRejected = false
                    var namedRejected = false
                    var reblendExportHeld = false
                    val failed = commitStandaloneRoot(outgoing?.ref?.id, ::stillOwned,
                        write = { catalog ->
                            if (verifiedNamed != null && (!namedVersionUnchanged() || !stillOwned())) {
                                namedRejected = true
                                NativeWorkResult.Failed(NativeWorkFailure.STALE)
                            } else if (catalogOpen == null) {
                                when {
                                    parked != null && catalog.active?.ref != outgoing?.ref ->
                                        NativeWorkResult.Failed(NativeWorkFailure.STALE)
                                    parked != null && withContext(Dispatchers.IO) {
                                        startupJournal.read(ExportWorkspace.PHOTO)?.let { record ->
                                            (record.nativeOwnerId ?: record.id) == pending.token.ownerId &&
                                                record.restoreNativeDraft
                                        } == true
                                    } -> {
                                        reblendExportHeld = true
                                        NativeWorkResult.Failed(NativeWorkFailure.STALE)
                                    }
                                    parked == null && outgoing != null &&
                                        !suppressStandalonePhotoRestore(pending.token.ownerId) ->
                                        NativeWorkResult.Failed(NativeWorkFailure.STORAGE)
                                    else -> {
                                        if (hdrMerge != null || focusStack != null || panorama != null) {
                                            compositePublicationSubmitted = true
                                        }
                                        val result = nativeStore.acknowledge(catalog.revision, staged, displaced = parked)
                                        if (result is NativeWorkResult.Ok && packaged != null) {
                                            withContext(Dispatchers.IO) { packaged.adopted() }
                                        }
                                        if (parked != null && result is NativeWorkResult.Failed &&
                                            result.reason == NativeWorkFailure.STALE) compositePublicationSubmitted = false
                                        result
                                    }
                                }
                            } else {
                                var suppressed = emptyList<PendingExport>()
                                var outcome: NativeWorkResult<NativeWorkCatalog>? = null
                                // The standalone writer has already checked its root. Keep the catalog
                                // verification authoritative through the native CAS on IO, then return
                                // to Main with no catalog lock held for any Compose state update.
                                val lease = regularCatalogStore.withVerifiedSnapshot { latest ->
                                    val target = catalogOpen.target
                                    if (!stillOwned() || !target.matches(latest.catalog.item(target.itemId)) ||
                                        latest.catalog.sourceAsset(catalogOpen.source.id) != catalogOpen.source) {
                                        return@withVerifiedSnapshot
                                    }
                                    val records = if (outgoing == null) emptyList()
                                        else suppressPhotoRestoreRecords(pending.token.ownerId)
                                    outcome = if (records == null) {
                                        NativeWorkResult.Failed(NativeWorkFailure.STORAGE)
                                    } else {
                                        suppressed = records
                                        nativeStore.acknowledge(catalog.revision, staged)
                                    }
                                }
                                if (lease is RegularCatalogStore.Result.Ok && stillOwned()) {
                                    catalogSnapshot = lease.value
                                }
                                photoExport.adoptNativeDisposition(suppressed)
                                outcome ?: NativeWorkResult.Failed(NativeWorkFailure.STALE).also {
                                    catalogRejected = true
                                }
                            }
                        },
                        onCommitted = { catalog ->
                            nativeActive = NativeWorkLoaded(requireNotNull(catalog.active).ref, staged.state)
                            install()
                            if (packaged != null) {
                                history = regular.history
                                notice = "Photo package opened"
                            }
                        })
                    if (failed != null && stillOwned()) {
                        if (namedRejected) cancelDeparture()
                        reportOpenFailure(when {
                            namedRejected -> "This saved project changed. Open it again. Your photo is unchanged."
                            reblendExportHeld -> when {
                                hdrMotionRevision -> "Finish or dismiss the previous export before revising this HDR merge. Your HDR merge is unchanged."
                                focusRevision -> "Finish or dismiss the previous export before revising this focus stack. Your focus stack is unchanged."
                                else -> "Finish or dismiss the previous export before reblending. Your panorama is unchanged."
                            }
                            catalogRejected -> "This catalog item changed or could not be verified. Your photo is unchanged."
                            else -> nativeWorkMessage(failed)
                        })
                    }
                } finally {
                    withContext(NonCancellable) {
                        nativeStore.release(staged)
                        parked?.let { nativeStore.release(it) }
                    }
                }
            })
    }

    fun selectRegularCatalogCollection(id: UUID?) {
        if (catalogSelectedCollection != id) {
            catalogSelectedCollection = id
            catalogCollectionSelectionToken = Any()
        }
    }

    fun refreshRegularCatalog() {
        if (busy || exporting || catalogBusy || pendingDeparture != null || cancelDraft()) return
        catalogCollectionSelectionToken = Any()
        showCatalog = true
        regularCatalogBackup = null
        catalogXmpSelection = null
        catalogBusy = true
        catalogStatus = null
        catalogSnapshot = null
        catalogUnreadable = null
        catalogDuplicateReport = null
        scope.launch {
            try {
                when (val result = regularCatalogStore.loadForRecovery()) {
                    is RegularCatalogStore.Result.Ok -> {
                        catalogSnapshot = result.value
                        if (catalogSelectedItem?.let(result.value.catalog::item) == null) catalogSelectedItem = null
                        if (catalogSelectedCollection?.let(result.value.catalog::collection) == null) {
                            selectRegularCatalogCollection(null)
                        }
                    }
                    is RegularCatalogStore.Result.Failed -> {
                        catalogUnreadable = result.unreadable
                        catalogStatus = if (result.unreadable != null) {
                            "The local catalog could not be read. Recover it from a verified backup."
                        } else "Could not read the catalog. Your photo is unchanged."
                    }
                }
            } finally {
                catalogBusy = false
            }
        }
    }

    fun cancelRegularCatalogDuplicateScan() {
        val scan = catalogDuplicateJob ?: return
        catalogDuplicateCancelling = true
        catalogStatus = "Finishing canceled duplicate check…"
        scan.cancel()
    }

    fun findRegularCatalogDuplicates() {
        val expected = catalogSnapshot ?: return
        if (!showCatalog || catalogBusy || catalogDuplicateJob != null || catalogPickerRequest != null ||
            busy || exporting || pendingDeparture != null) return
        catalogDuplicateReport = null
        catalogStatus = "Checking original files…"
        val owner = WorkspaceOperationToken(photoOwnerId, contentRevision)
        val task = scope.launch(start = CoroutineStart.LAZY) {
            val job = currentCoroutineContext()[Job]
            try {
                val report = RegularCatalogDuplicates.scan(expected.catalog, CATALOG_MEDIA_LIMIT) {
                    resolver.openInputStream(Uri.parse(it))
                }
                val latest = (regularCatalogStore.load() as? RegularCatalogStore.Result.Ok)?.value
                if (catalogDuplicateJob !== job || !showCatalog || owner.ownerId != photoOwnerId ||
                    owner.contentRevision != contentRevision) return@launch
                when {
                    latest == null -> catalogStatus = "Could not verify the current catalog. Your photo is unchanged."
                    latest.identity != expected.identity -> {
                        catalogSnapshot = latest
                        catalogStatus = "The catalog changed. Run the duplicate check again."
                    }
                    else -> {
                        catalogDuplicateReport = report
                        catalogSelectedItem = null
                        catalogStatus = null
                    }
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                if (catalogDuplicateJob === job)
                    catalogStatus = "Could not check the catalog's original files. Your photo is unchanged."
            } finally {
                if (catalogDuplicateJob === job) {
                    if (catalogDuplicateCancelling && catalogStatus == "Finishing canceled duplicate check…")
                        catalogStatus = null
                    catalogDuplicateCancelling = false
                    catalogDuplicateJob = null
                }
            }
        }
        catalogDuplicateJob = task
        task.start()
    }

    fun reconcileRegularCatalogSelection(catalog: RegularCatalog?) {
        val selected = catalogSelectedItem ?: return
        if (catalog == null || catalog.query(catalogFilters.query(catalogSelectedCollection)).none { it.id == selected }) {
            catalogSelectedItem = null
        }
    }

    fun mutateRegularCatalog(
        success: String,
        selectAfter: UUID? = null,
        checkOwner: () -> Unit = {},
        selectCollectionAfter: UUID? = null,
        selectedTarget: RegularCatalogItemTarget? = null,
        selectedCollectionTarget: RegularCatalogCollectionTarget? = null,
        collectionSelectionToken: Any? = null,
        onPublished: (() -> Unit)? = null,
        releaseImports: (() -> Unit)? = null,
        showMovedFolder: Boolean = false,
        unchanged: String? = null,
        change: suspend (RegularCatalog) -> RegularCatalog.Update
    ) {
        val expected = catalogSnapshot ?: return
        fun ownsSelection(): Boolean {
            if (selectedTarget == null && selectedCollectionTarget == null) return true
            if (!showCatalog || pendingDeparture != null || workspaceNavigation.current != WorkspaceMode.PHOTO) return false
            val catalog = catalogSnapshot?.catalog
            if (selectedTarget != null && (catalogSelectedItem != selectedTarget.itemId ||
                    !selectedTarget.matches(catalog?.item(selectedTarget.itemId)))) return false
            return selectedCollectionTarget == null || (
                catalogCollectionSelectionToken === collectionSelectionToken &&
                    catalogSelectedCollection == selectedCollectionTarget.collectionId &&
                    selectedCollectionTarget.matchesManual(catalog?.collection(selectedCollectionTarget.collectionId)) &&
                    !showRegularBatch && regularCatalogBackup == null && catalogXmpSelection == null &&
                    catalogPickerRequest == null && catalogDuplicateReport == null
                )
        }
        fun checkMutationOwner() {
            checkOwner()
            if (!ownsSelection()) throw CancellationException("The selected Catalog entry changed.")
        }
        if (!showCatalog || catalogBusy || (catalogDuplicateJob != null && !catalogDuplicateCancelling) ||
            busy || exporting || pendingDeparture != null || !ownsSelection()) return
        catalogDuplicateReport = null
        catalogBusy = true
        catalogStatus = null
        fun showSnapshot(snapshot: RegularCatalogStore.Snapshot?, adopted: Boolean) {
            val movedItem = if (adopted && showMovedFolder && ownsSelection())
                selectAfter?.let { snapshot?.catalog?.item(it) } else null
            catalogSnapshot = snapshot
            if (movedItem != null) {
                catalogFilters = catalogFilters.copy(folderId = movedItem.folderId)
                selectRegularCatalogCollection(null)
                catalogSelectedItem = movedItem.id
                return
            }
            if (catalogFilters.folderId?.let { snapshot?.catalog?.folder(it) == null } == true)
                catalogFilters = catalogFilters.copy(folderId = null)
            if (catalogSelectedCollection?.let { snapshot?.catalog?.collection(it) == null } == true)
                selectRegularCatalogCollection(null)
            if (catalogFilters.folderId != null &&
                catalogSelectedItem?.let { snapshot?.catalog?.item(it)?.folderId != catalogFilters.folderId } == true)
                catalogSelectedItem = null
            val maySelect = adopted && ownsSelection()
            if (maySelect && selectAfter != null) {
                catalogSelectedItem = selectAfter
                selectRegularCatalogCollection(null)
            } else {
                reconcileRegularCatalogSelection(snapshot?.catalog)
            }
            if (maySelect && selectCollectionAfter != null) {
                catalogSelectedItem = null
                selectRegularCatalogCollection(selectCollectionAfter)
            }
        }
        scope.launch {
            try {
                checkMutationOwner()
                when (val update = change(expected.catalog)) {
                    is RegularCatalog.Update.Rejected -> catalogStatus = when (update.reason) {
                        RegularCatalog.Rejection.STALE, RegularCatalog.Rejection.MISSING ->
                            if (selectedCollectionTarget != null) "This collection changed. Reopen the catalog and try again."
                            else "This catalog item changed. Reopen the catalog and try again."
                        RegularCatalog.Rejection.INVALID_METADATA -> "Enter a valid catalog name."
                        RegularCatalog.Rejection.FOLDER_CONFLICT -> "Choose a different name or parent folder."
                        RegularCatalog.Rejection.FOLDER_NOT_EMPTY -> "Move its photos and folders before removing this folder."
                        else -> "The catalog could not apply this change."
                    }
                    is RegularCatalog.Update.Accepted -> {
                        if (update.catalog === expected.catalog) {
                            val latest = (regularCatalogStore.load() as? RegularCatalogStore.Result.Ok)?.value
                            showSnapshot(latest, latest != null && latest.identity == expected.identity)
                            catalogStatus = when {
                                latest == null -> "Could not verify the current catalog."
                                latest.identity == expected.identity -> unchanged ?: success
                                else -> "The catalog changed. Check the refreshed entries before trying again."
                            }
                            return@launch
                        }
                        suspend fun publish() {
                            when (val committed = regularCatalogStore.commit(expected.identity, update.catalog, ::checkMutationOwner)) {
                                is RegularCatalogStore.Result.Ok -> {
                                    onPublished?.invoke()
                                    showSnapshot(committed.value, adopted = true)
                                    catalogStatus = success
                                }
                                is RegularCatalogStore.Result.Failed -> {
                                    if (committed.reason == RegularCatalogStore.Failure.STALE ||
                                        committed.reason == RegularCatalogStore.Failure.PUBLICATION_UNVERIFIED) {
                                        val recovered = (regularCatalogStore.load() as? RegularCatalogStore.Result.Ok)?.value
                                        val adopted = committed.attemptedIdentity?.let { it == recovered?.identity } == true
                                        if (adopted) onPublished?.invoke()
                                        showSnapshot(recovered, adopted)
                                        catalogStatus = if (adopted) success else
                                            "The catalog changed. Check the refreshed entries before trying again."
                                    } else catalogStatus = "Could not save this catalog change."
                                }
                            }
                        }
                        if (onPublished == null) publish()
                        else {
                            // Finish acknowledging the library and its grants as one transaction.
                            currentCoroutineContext().ensureActive()
                            withContext(NonCancellable) { publish() }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                catalogStatus = "There is not enough memory to read this catalog photo."
            } catch (error: Exception) {
                catalogStatus = error.message ?: "Could not apply this catalog change."
            } finally {
                try {
                    if (releaseImports != null) withContext(NonCancellable + Dispatchers.IO) { releaseImports() }
                } finally {
                    catalogBusy = false
                }
            }
        }
    }

    fun addRegularCatalogPhoto(uri: Uri, current: Bitmap? = null, pick: CatalogPick = CatalogPick.PHOTO) {
        // The picker registers a neutral item. Add current captures the editor's completed recipe.
        val owner = WorkspaceOperationToken(photoOwnerId, contentRevision)
        val edits = if (current == null) EditDocument() else document
        val knownAssetId = if (current != null) standaloneRegularRoot()?.state?.regular?.sourceId
            ?.takeIf { it.startsWith(CATALOG_SOURCE_PREFIX) }
            ?.removePrefix(CATALOG_SOURCE_PREFIX)?.let { UUID.fromString(it) } else null
        val itemId = UUID.randomUUID()
        val folderId = catalogFilters.folderId
        val normalizedUri = uri.normalizeScheme()
        mutateRegularCatalog("Photo added to the catalog.", selectAfter = itemId) { catalog ->
            try {
                resolver.takePersistableUriPermission(normalizedUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                // Some providers supply a URI already readable by the app.
            }
            val knownAsset = knownAssetId?.let {
                catalog.sourceAsset(it)?.takeIf { asset -> asset.uri == normalizedUri.toString() }
                    ?: throw IOException("The current catalog source is unavailable.")
            }
            val registration = if (current == null) readNewCatalogAsset(context, normalizedUri, pick) else {
                val media = readCatalogMedia(context, normalizedUri, knownAsset?.mediaIdentity())
                try {
                    if (!media.bitmap.sameAs(current) || precisionSource != null ||
                        photoOwnerId != owner.ownerId || contentRevision != owner.contentRevision) {
                        throw IOException("The current photo changed before it could be cataloged.")
                    }
                    RegularCatalog.SourceAsset(UUID.randomUUID(), normalizedUri.toString(),
                        media.identity.sha256, media.identity.byteLength)
                } finally {
                    media.bitmap.recycle()
                }
            }
            val asset = catalog.matchingOriginal(registration)
            val name = catalogPhotoName(resolver, normalizedUri)
            if (current != null && (photoOwnerId != owner.ownerId || contentRevision != owner.contentRevision)) {
                throw IOException("The current photo changed before it could be cataloged.")
            }
            catalog.importOriginal(asset, itemId, UUID.randomUUID(), name, edits, folderId)
        }
    }

    fun importRegularCatalogPhotos(picked: List<Uri>, pick: CatalogPick) {
        val uris = picked.map(Uri::normalizeScheme).distinct()
        if (uris.isEmpty()) return
        if (uris.size > CATALOG_IMPORT_LIMIT) {
            catalogStatus = "Choose up to $CATALOG_IMPORT_LIMIT photos at a time."
            return
        }
        val ids = uris.map { UUID.randomUUID() }
        val folderId = catalogFilters.folderId
        val grants = mutableListOf<ProLinkGrantLeases.Lease>()
        val token = WorkspaceOperationToken(photoOwnerId, contentRevision)
        fun checkCatalogOwner() {
            if (!showCatalog || workspaceNavigation.current != WorkspaceMode.PHOTO || pendingDeparture != null ||
                photoOwnerId != token.ownerId || contentRevision != token.contentRevision) {
                throw CancellationException("Catalog import no longer owns its workspace.")
            }
        }
        val success = if (uris.size == 1) "Photo added to the catalog." else "${uris.size} photos added to the catalog."
        mutateRegularCatalog(success, selectAfter = ids.first(), checkOwner = ::checkCatalogOwner,
            onPublished = { grants.forEach(ProLinkGrantLeases.Lease::adopted) },
            releaseImports = { grants.forEach(ProLinkGrantLeases.Lease::close) }
        ) { original ->
            // Finish acquiring grants before authenticating any source in the batch.
            withContext(Dispatchers.IO) {
                val operation = currentCoroutineContext()
                for (uri in uris) {
                    operation.ensureActive()
                    holdRegularOriginalGrant(resolver, uri)?.let(grants::add)
                }
            }
            var catalog = original
            for ((index, uri) in uris.withIndex()) {
                checkCatalogOwner()
                val registration = readNewCatalogAsset(context, uri, pick)
                val asset = catalog.matchingOriginal(registration)
                val name = catalogPhotoName(resolver, uri)
                when (val added = catalog.importOriginal(asset, ids[index], UUID.randomUUID(), name, folderId = folderId)) {
                    is RegularCatalog.Update.Accepted -> catalog = added.catalog
                    is RegularCatalog.Update.Rejected -> return@mutateRegularCatalog added
                }
            }
            RegularCatalog.Update.Accepted(catalog)
        }
    }

    fun offerCurrentCatalogEditsCopy(target: RegularCatalogItemTarget): ((String) -> Unit)? {
        val catalog = catalogSnapshot?.catalog ?: return null
        val asset = catalog.sourceAsset(target.sourceAssetId) ?: return null
        val expectedPrecision = asset.precisionIdentity()
        val precisionFormat = asset.precisionFormat
        val openedPrecision = precisionSource
        val identity = asset.mediaIdentity()
        if (expectedPrecision == null) {
            if (catalogIdentity != identity || openedPrecision != null) return null
        } else if (openedPrecision == null || openedPrecision.format != precisionFormat ||
            openedPrecision.identity != expectedPrecision) return null
        if (openedPrecision?.inputWorkingProfile()?.space != asset.managedProfile) return null
        val uri = sourceUri ?: return null
        val photo = original ?: return null
        val owner = photoOwnerId
        val revision = contentRevision
        val edits = document
        val sourceId = CATALOG_SOURCE_PREFIX + asset.id
        if (!target.matches(catalog.item(target.itemId)) || asset.uri != uri.toString() ||
            standaloneRegularRoot(owner)?.state?.regular?.sourceId != sourceId) return null

        val checkOwner = {
            check(showCatalog && photoOwnerId == owner && contentRevision == revision && document == edits &&
                sourceUri == uri && original === photo && precisionSource === openedPrecision &&
                (expectedPrecision != null || catalogIdentity == identity) &&
                standaloneRegularRoot(owner)?.state?.regular?.sourceId == sourceId) {
                "The current photo changed before its edits could be copied."
            }
        }
        return { name ->
            val copyId = UUID.randomUUID()
            mutateRegularCatalog("Virtual copy created from your current edits.", selectAfter = copyId,
                checkOwner = checkOwner) { current ->
                if (!target.matches(current.item(target.itemId)) || current.sourceAsset(asset.id) != asset) {
                    RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE)
                } else {
                    if (expectedPrecision != null) {
                        readVerifiedCatalogBytes(context, uri, identity) { stage, _, check ->
                            stage.inputStream().use { asset.openPrecision(it, check) }
                        }
                    } else {
                        val verified = readCatalogMedia(context, uri, identity)
                        try {
                            check(verified.bitmap.sameAs(photo)) { "The catalog source has changed." }
                        } finally {
                            verified.bitmap.recycle()
                        }
                    }
                    checkOwner()
                    current.virtualCopy(target.itemId, target.itemVersion, copyId, UUID.randomUUID(), name, edits)
                }
            }
        }
    }

    fun openRegularCatalogItem(target: RegularCatalogItemTarget, originalSource: Boolean) {
        val catalog = catalogSnapshot?.catalog ?: return
        val item = catalog.item(target.itemId)
        val asset = catalog.sourceAsset(target.sourceAssetId)
        if (!target.matches(item) || asset == null) {
            catalogStatus = "This catalog item changed. Reopen the catalog and try again."
            return
        }
        if (asset.byteLength !in 1L..CATALOG_MEDIA_LIMIT) {
            catalogStatus = "This photo exceeds the catalog size limit."
            return
        }
        catalogStatus = null
        val edits = if (originalSource) EditDocument() else requireNotNull(item).head.document()
        requestPhotoReplacement(PhotoReplacement(
            Uri.parse(asset.uri), edits, precisionFormat = asset.precisionFormat,
            catalogOpen = CatalogPhotoOpen(target, asset)
        ))
    }

    if (onCollageChildCheckpoint != null) {
        val opened = sourceUri
        val verified = collageSourceIdentity
        val entry = tileEntryBaseline
        val eligible = entry != null && opened != null && verified != null && original != null &&
            !busy && !exporting && !painting && !liveGesture && gestureStart == null && !showTextDialog
        val child = if (eligible && (opened?.toString() != entry?.uri || document != entry?.edits ||
                history.undo.isNotEmpty() || history.redo.isNotEmpty())) {
            CollageChildPhotoState(
                editorOwner = photoOwnerId, revision = contentRevision,
                uri = checkNotNull(opened).toString(), source = checkNotNull(verified),
                edits = document, clean = baselineDocument, history = history, saved = activePhotoProject,
                tool = selectedTab.name, activeLook = activeLook, selectedPrivacy = selectedPrivacy,
                creative = creativeTools, chromeVisible = chromeVisible, zoom = zoom, panX = panX, panY = panY,
                savedOriginalUri = restoredCollageChild?.takeIf {
                    it.editorOwner == photoOwnerId && it.saved == activePhotoProject && it.uri == opened.toString()
                }?.savedOriginalUri,
                mixerTarget = dockMixerTarget.takeIf { selectedTab == EditTab.MIXER },
                developTarget = dockDevelopTarget?.takeIf { it.tab == selectedTab },
                frameControl = dockFrameControl.takeIf { selectedTab == EditTab.FRAMES && document.creative.frame != null },
                cropAdjustment = dockCropAdjustment.takeIf { selectedTab == EditTab.CROP }
            )
        } else null
        SideEffect { onCollageChildCheckpoint(child) }
    }

    fun captureRegularWork(): NativeRegularState? {
        val uri = sourceUri ?: return null
        val prior = nativeActive?.state?.regular?.takeIf { it.ownerId == photoOwnerId && it.uri == uri }
        return NativeRegularState(
            ownerId = photoOwnerId,
            sourceId = prior?.sourceId ?: photoOwnerId,
            sourceRevision = prior?.sourceRevision ?: 0,
            contentRevision = contentRevision,
            uri = uri,
            document = document,
            entry = prior?.entry ?: if (recoverStandaloneRegular) photoEntryDocument else baselineDocument,
            clean = baselineDocument,
            reset = prior?.reset ?: EditDocument(),
            history = history,
            savedRef = activePhotoProject,
            precision = precisionSource?.identity,
            precisionFormat = precisionSource?.format ?: RegularPrecisionFormat.PNG16,
            ordinaryOriginalProof = prior?.ordinaryOriginalProof,
            viewport = settledRegularViewport.takeIf { standaloneRegularRoot() != null }?.let { settled ->
                val view = settled.viewport
                view.copy(
                    selectedStickerId = presentRegularStickerId(view.selectedStickerId),
                    // The same ordinal can name a different object after a recipe edit.
                    selectedObjectIndex = view.selectedObjectIndex.takeIf { settled.ordinalRevision == contentRevision },
                    frameControl = view.frameControl.takeIf { precisionSource == null && document.creative.frame != null }
                )
            }
        )
    }

    fun startPhotoPackage(action: RegularPhotoPackageAction) {
        if (busy || exporting || pendingDeparture != null || switchRequest != null ||
            photoPackageTransfer != null || cancelDraft()) return
        notice = ""
        photoPackageTransfer = RegularPhotoPackageTransfer(WorkspaceOperationToken(photoOwnerId, contentRevision), action)
    }

    fun savePhotoPackage(withOriginal: Boolean) {
        if (busy || exporting || photoPackageTransfer != null) return
        val state = captureRegularWork() ?: return
        val size = sourceSize ?: return
        if (nativeActive?.state?.link != null) {
            notice = "This photo is linked to an editable Pro project. Preserve both workspaces with Save project."
            return
        }
        val exact = runCatching {
            state.precision?.let { RegularPortablePhotoFile.Fingerprint(it.sha256, it.byteLength) }
                ?: collageSourceIdentity?.let { RegularPortablePhotoFile.Fingerprint(it.sha256, it.bytes) }
                ?: catalogIdentity?.let { RegularPortablePhotoFile.Fingerprint(it.sha256, it.byteLength) }
        }.getOrNull()
        if (exact == null) {
            notice = "The current original could not be verified for packaging. Reopen the intended photo and try again."
            return
        }
        val recipe = try {
            RegularPortablePhotoRecipe(state.document, state.reset, state.history,
                state.precisionFormat.takeIf { state.precision != null }, size.first, size.second,
                assignedSourceProfile = state.precision?.assignedSourceProfile)
        } catch (problem: IllegalArgumentException) {
            notice = problem.message ?: "This photo uses edits outside the portable package format."
            return
        }
        startPhotoPackage(RegularPhotoPackageAction.Save(state.uri, recipe, exact, withOriginal))
    }

    fun settledProView(session: ProWorkspaceSession, document: ProDocument): NativeProViewContext? {
        val view = session.settledContext ?: return null
        val workId = session.saveTarget.workId
        val contentRevision = session.contentRevision
        val sourceRevision = session.sourceRevision
        // The child can publish a new document before the corresponding session.
        if (session.settledContextDocument !== document) {
            return NativeProViewContext.neutral(workId, contentRevision, sourceRevision)
        }
        val settled = view.normalizedFor(document, workId, contentRevision, sourceRevision)
        // The first-install cue belongs to the mounted host, outside durable Save snapshots.
        return if (settled.selectionUnavailable) settled.copy(selectionUnavailable = false) else settled
    }

    fun captureProWork(): NativeProState? {
        val session = proSession
        val document = proDocument
        if (!session.documentEstablished && document.layers.isEmpty() &&
            session.history.undo.isEmpty() && session.history.redo.isEmpty()) return null
        return NativeProState(
            ownerId = session.ownerId,
            document = document,
            documentEstablished = session.documentEstablished,
            contentRevision = session.contentRevision,
            sourceRevision = session.sourceRevision,
            selectedLayer = session.selectedLayer,
            saveTarget = session.saveTarget,
            nextWorkId = session.nextWorkId,
            entry = session.entryDocument,
            reset = session.resetDocument,
            baselines = session.baselines,
            history = session.history,
            settledContext = settledProView(session, document)
        )
    }

    fun captureNativeWork(mode: NativeWorkMode): NativeWorkState {
        val regular = captureRegularWork()
        val capturedPro = captureProWork()
        val receiptPro = if (mode == NativeWorkMode.PRO) proWorkingSaveReceipt?.expected?.pro else null
        // View settlement alone must not change an otherwise exact Save acknowledgment.
        val pinnedView = receiptPro?.let { expected ->
            capturedPro?.copy(settledContext = expected.settledContext)?.takeIf { it == expected }
        }
        val pro = pinnedView ?: capturedPro
        val current = nativeActive?.state?.takeIf {
            when (mode) {
                NativeWorkMode.REGULAR -> regular != null && it.regular?.ownerId == regular.ownerId
                NativeWorkMode.PRO -> pro != null && it.pro?.nativeOwnerKey() == pro.nativeOwnerKey()
            }
        }
        val activeRegular = regular?.takeIf { mode == NativeWorkMode.REGULAR || current?.regular?.ownerId == it.ownerId }
        val activePro = pro?.takeIf { mode == NativeWorkMode.PRO || current?.pro?.nativeOwnerKey() == it.nativeOwnerKey() }
        return NativeWorkState(
            id = current?.id ?: activeRegular?.ownerId ?: activePro?.ownerId ?: UUID.randomUUID().toString(),
            mode = mode, regular = activeRegular, pro = activePro, link = current?.link
        )
    }

    suspend fun prepareNativePhoto(
        state: NativeWorkState, recoveredOwner: Boolean = false,
        onPreparationStage: ((String) -> Unit)? = null
    ): PreparedRegularPhoto? {
        val regular = state.regular ?: return null
        if (recoveredOwner && regular.uri.authority == context.packageName + ".nativework") {
            withContext(Dispatchers.IO) { RegularPortablePhotoFile.restoreAcceptedArtwork(context, regular.uri) }
        }
        val expected = regular.precision
        if (expected != null) {
            val currentCamera = precisionSource?.takeIf {
                regular.precisionFormat == RegularPrecisionFormat.CANON_500D_CR2 &&
                    it.format == regular.precisionFormat && it.identity == expected && sourceUri == regular.uri
            }
            if (currentCamera != null) {
                // Revalidate provider bytes before using the immutable decoded sensor already mounted.
                withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    val input = resolver.openInputStream(regular.uri) ?: throw IOException("The RAW original is unavailable.")
                    input.use { RegularPrecisionSource.verifyOriginal(it, expected) { job.ensureActive() } }
                }
                return prepareDecodedPrecisionPhoto(context, currentCamera, regular.document)
            }
            return preparePrecisionPhoto(
                context, regular.uri, regular.document, expected, regular.precisionFormat, onPreparationStage
            )
        }
        if (regular.sourceId.startsWith(CATALOG_SOURCE_PREFIX)) {
            val id = UUID.fromString(regular.sourceId.removePrefix(CATALOG_SOURCE_PREFIX))
            val snapshot = (regularCatalogStore.load() as? RegularCatalogStore.Result.Ok)?.value
            val asset = snapshot?.catalog?.sourceAsset(id)?.takeIf { it.uri == regular.uri.toString() }
                ?: throw IOException("The catalog photo is unavailable.")
            return prepareCatalogPhoto(context, regular.uri, asset.mediaIdentity(), regular.document)
        }
        val ordinaryProof = regular.ordinaryOriginalProof.takeIf { state.mode == NativeWorkMode.REGULAR }
        if (ordinaryProof != null) {
            return prepareRegularPhoto(resolver, regular.uri, regular.document, verifiedContext = context,
                expectedSource = ordinaryProof, stickers = regularStickerBitmaps(context))
        }
        if (precisionSource == null && catalogIdentity == null && regular.uri == sourceUri && original != null &&
            regular.document.creative.stickers.isEmpty()) {
            return null
        }
        val retained = RegularPortablePhotoFile.retainedRasterProof(context, regular.uri)
        return prepareRegularPhoto(resolver, regular.uri, regular.document,
            verifiedContext = context.takeIf { retained != null || verifyPhotoForPackage() },
            expectedSource = retained, stickers = regularStickerBitmaps(context),
            allowUnverifiedFallback = retained == null)
    }

    fun applyNativeProWork(pro: NativeProState?, initialNotice: String? = null) {
        val settledView = pro?.let {
            it.settledContext?.normalizedFor(it.document, it.saveTarget.workId, it.contentRevision, it.sourceRevision)
        }
        proDocument = pro?.document ?: ProDocument()
        // Use the reference Compose kept when the decoded document is structurally equal.
        val installedDocument = proDocument
        proSession = if (pro == null) ProWorkspaceSession() else ProWorkspaceSession(
            documentEstablished = pro.documentEstablished, selectedLayer = pro.selectedLayer,
            history = pro.history, resetDocument = pro.reset, saveTarget = pro.saveTarget,
            nextWorkId = pro.nextWorkId, entryDocument = pro.entry, baselines = pro.baselines,
            ownerId = pro.ownerId, contentRevision = pro.contentRevision, sourceRevision = pro.sourceRevision,
            initialNotice = initialNotice,
            settledContext = settledView,
            settledContextDocument = installedDocument.takeIf { settledView != null }
        )
    }

    fun applyNativeWork(
        state: NativeWorkState,
        prepared: PreparedRegularPhoto?,
        preserveIndependentPro: Boolean = false,
        initialProNotice: String? = null
    ) {
        val regular = state.regular
        if (regular == null) {
            if (sourceUri != null) closeCurrentPhoto(recoveryResolved = true)
        } else {
            if (prepared != null) {
                installPreparedPhoto(prepared, regular.uri, regular.document,
                    establishBaseline = true, projectRef = regular.savedRef, restoredOwnerId = regular.ownerId)
                if (isStandaloneRegular(state)) {
                    regular.viewport?.let { restoreRegularViewport(it, regular.contentRevision) }
                }
            }
            photoOwnerId = regular.ownerId
            contentRevision = regular.contentRevision
            activePhotoProject = regular.savedRef
            document = regular.document
            baselineUri = regular.uri.toString()
            baselineDocument = regular.clean
            photoEntryDocument = regular.entry
            history = regular.history
        }
        if (!preserveIndependentPro) applyNativeProWork(state.pro, initialNotice = initialProNotice)
    }

    fun markLinkedProClean(expected: NativeProState?) {
        if (expected == null || expected.nativeOwnerKey() != proSession.nativeOwnerKey() ||
            expected.contentRevision != proSession.contentRevision || proDocument != expected.document) return
        val work = proSession.saveTarget.workId
        val entry = proSession.baselines[work]?.entryDocument ?: proSession.entryDocument ?: proDocument
        proSession = proSession.copy(baselines = proSession.baselines + (work to ProWorkBaseline(entry, proDocument)))
    }

    fun markLinkedRegularClean(expected: NativeRegularState?) {
        if (expected == null || expected.ownerId != photoOwnerId ||
            expected.contentRevision != contentRevision || expected.document != document) return
        baselineUri = expected.uri.toString()
        baselineDocument = expected.document
    }

    fun clearSwitchRequest() {
        switchRequest = null
        switchName = null
        switchCollision = null
        switchError = null
    }

    fun ownsProCapture(captured: ProDocument, session: ProWorkspaceSession): Boolean =
        proDocument === captured && session.isCheckpointReadyFor(captured) &&
            proSession.isCheckpointReadyFor(captured) && session.checkpointBinding == proSession.checkpointBinding

    fun ownsProSource(source: NativeWorkState): Boolean {
        if (source.mode != NativeWorkMode.PRO) return true
        if (!proSession.isCheckpointReadyFor(proDocument)) return false
        val expected = source.pro ?: return captureProWork() == null
        return expected.document === proDocument && expected.ownerId == proSession.ownerId &&
            expected.nativeOwnerKey() == proSession.nativeOwnerKey() &&
            expected.saveTarget.workId == proSession.saveTarget.workId &&
            expected.contentRevision == proSession.contentRevision && expected.sourceRevision == proSession.sourceRevision
    }

    fun switchOwned(request: RegularProSwitchRequest): Boolean =
        switchRequest === request && photoOwnerId == request.regularOwner &&
            contentRevision == request.regularRevision && proSession.ownerId == request.proOwner &&
            proSession.contentRevision == request.proRevision &&
            workspaceNavigation.current == request.source.mode.workspace() && ownsProSource(request.source)

    fun switchBecameStale(request: RegularProSwitchRequest): Boolean {
        if (switchOwned(request)) return false
        if (switchRequest === request) {
            clearSwitchRequest()
            notice = nativeWorkMessage(NativeWorkFailure.STALE)
        }
        return true
    }

    fun regularBringUnavailable(source: NativeWorkState): String? {
        if (source.mode != NativeWorkMode.REGULAR || source.supportsPrecisionBring()) return null
        return if (source.link?.isLayeredPrecision == true) {
            "Bring supports Exposure, White Balance, Tone, Curves, Color, Detail, profile assignment and working-profile conversion for this layered 16-bit composition."
        } else {
            "Bring to Pro is unavailable for this work. Bring supports exposure, color profiles, white balance, " +
                "tone, curves and color adjustments on supported 16-bit PNG and TIFF photos."
        }
    }

    fun launchNativeSwitch(request: RegularProSwitchRequest, bring: Boolean, save: ProjectSaveIntent? = null) {
        if (switchBusy || switchBecameStale(request)) return
        if (bring) regularBringUnavailable(request.source)?.let {
            switchError = it
            return
        }
        val ordinarySave = request.source.regular?.takeIf {
            isStandaloneRegular(request.source) && it.precision == null && it.uri == sourceUri &&
                catalogIdentity == null && it.uri.authority != context.packageName + ".nativework"
        }
        val ordinarySaveProof = collageSourceIdentity.takeIf { ordinarySave != null }
        switchBusy = true
        switchError = null
        scope.launch {
            var preparedPhoto: PreparedRegularPhoto? = null
            var stagedDerivative: NativeDerivativeRef? = null
            var stagedFinish: ProLinkedFinishRef? = null
            val stagedManifests = mutableListOf<NativeWorkPrepared>()
            try {
                val catalog = when (val recovered = readNativeCatalogForTransition()) {
                    is NativeWorkResult.Ok -> recovered.value
                    is NativeWorkResult.Failed -> {
                        switchError = nativeWorkMessage(recovered.reason)
                        return@launch
                    }
                }
                val staged = if (bring) when (val result = prepareBring(nativeStore, resolver, request.source,
                    onDerivative = { stagedDerivative = it }, onFinish = { stagedFinish = it })) {
                    is NativeWorkResult.Ok -> result.value
                    is NativeWorkResult.Failed -> {
                        switchError = nativeWorkMessage(result.reason)
                        return@launch
                    }
                } else null
                preparedPhoto = staged?.let { prepareNativePhoto(it) }
                val displaced = request.displaced?.let { snapshot ->
                    when (val result = nativeStore.prepare(snapshot)) {
                        is NativeWorkResult.Ok -> result.value.also { stagedManifests += it }
                        is NativeWorkResult.Failed -> {
                            switchError = nativeWorkMessage(result.reason)
                            return@launch
                        }
                    }
                }
                val next = staged?.let { snapshot ->
                    when (val result = nativeStore.prepare(snapshot)) {
                        is NativeWorkResult.Ok -> result.value.also { stagedManifests += it }
                        is NativeWorkResult.Failed -> {
                            switchError = nativeWorkMessage(result.reason)
                            return@launch
                        }
                    }
                }
                if (switchBecameStale(request)) return@launch
                if (save != null) {
                    val saved = when (val result = nativeStore.prepare(request.source)) {
                        is NativeWorkResult.Ok -> {
                            stagedManifests += result.value
                            beforeInlineWorkspaceSave(save)
                            if (ordinarySave != null && ordinarySaveProof != null) withContext(Dispatchers.IO) {
                                ProjectStore.saveNamed(context, save, ordinarySave.uri, ordinarySave.document,
                                    ordinaryOriginalProof = ordinarySaveProof)
                            } else nativeStore.saveNamed(save, result.value)
                        }
                        is NativeWorkResult.Failed -> ProjectSaveResult.Rejected(ProjectSaveFailure.STORAGE_FAILURE)
                    }
                    when (saved) {
                        is ProjectSaveResult.Saved -> {
                            // A completed named publication remains a save even if a
                            // later cancellation prevents the promised route change.
                            if (request.source.mode == NativeWorkMode.REGULAR && photoOwnerId == request.regularOwner) {
                                activePhotoProject = saved.project
                                baselineUri = request.source.regular?.uri?.toString()
                                baselineDocument = requireNotNull(request.source.regular).document
                                markLinkedProClean(request.source.pro)
                            } else if (request.source.mode == NativeWorkMode.PRO) {
                                val captured = requireNotNull(request.source.pro)
                                val key = captured.nativeOwnerKey()
                                if (proSession.nativeOwnerKey() == key &&
                                    proSession.saveTarget.savedRef == captured.saveTarget.savedRef) {
                                    if (workspaceNavigation.current == WorkspaceMode.PRO) {
                                        inlineProSaveAcknowledgement = ProInlineSaveAcknowledgement(
                                            key, captured.saveTarget.savedRef, captured.document, saved.project
                                        )
                                    } else {
                                        proSession = proSession.saved(captured.document, saved.project)
                                    }
                                    markLinkedRegularClean(request.source.regular)
                                }
                            }
                        }
                        is ProjectSaveResult.Exists -> {
                            if (switchOwned(request)) switchCollision = saved.project
                            return@launch
                        }
                        is ProjectSaveResult.Rejected -> {
                            if (switchOwned(request)) switchError = "Could not save the project. Current work is still open."
                            return@launch
                        }
                    }
                }
                if (switchBecameStale(request)) return@launch
                switchCommitting = true
                val committed = nativeStore.acknowledge(catalog.revision, next, displaced, route = request.destination)
                when (committed) {
                    is NativeWorkResult.Failed -> switchError = nativeWorkMessage(committed.reason)
                    is NativeWorkResult.Ok -> {
                        nativeCatalog = committed.value
                        nativeActive = next?.let { work ->
                            committed.value.active?.let { NativeWorkLoaded(it.ref, work.state) }
                        }
                        if (staged == null) {
                            closeCurrentPhoto(recoveryResolved = true)
                            proDocument = ProDocument()
                            proSession = ProWorkspaceSession()
                            inlineProSaveAcknowledgement = null
                        } else {
                            applyNativeWork(staged, preparedPhoto)
                            preparedPhoto = null
                        }
                        clearSwitchRequest()
                        workspaceNavigation = workspaceNavigation.open(request.destination.workspace())
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                if (switchOwned(request)) switchError = "There is not enough memory to prepare the other workspace."
            } catch (_: Exception) {
                if (switchOwned(request)) switchError = "Could not prepare the other workspace. Current work is still open."
            } finally {
                preparedPhoto?.discard()
                try {
                    withContext(NonCancellable) {
                        stagedManifests.forEach { nativeStore.release(it) }
                        stagedFinish?.let { nativeStore.release(it) }
                        stagedDerivative?.let { nativeStore.release(it) }
                    }
                } finally {
                    if (switchRequest == null) switchError = null
                    switchCommitting = false
                    switchBusy = false
                }
            }
        }
    }

    fun requestNativeSwitch(destination: NativeWorkMode) {
        if (!nativeReady || switchBusy || switchRequest != null || busy || exporting ||
            pendingDeparture != null || cancelDraft()) return
        val mode = when (workspaceNavigation.current) {
            WorkspaceMode.PHOTO -> NativeWorkMode.REGULAR
            WorkspaceMode.PRO -> NativeWorkMode.PRO
            else -> return
        }
        if (destination == mode || mode == NativeWorkMode.PRO && !proSession.isCheckpointReadyFor(proDocument)) return
        val source = captureNativeWork(mode)
        val target = captureNativeWork(destination)
        val targetHasWork = if (destination == NativeWorkMode.PRO) target.pro != null else target.regular != null
        val request = RegularProSwitchRequest(source, destination,
            target.takeIf { targetHasWork && it.id != source.id }, photoOwnerId, contentRevision,
            proSession.ownerId, proSession.contentRevision)
        if (!request.hasWork && request.displaced == null && nativeActive == null &&
            nativeCatalog?.route == null) {
            workspaceNavigation = workspaceNavigation.open(destination.workspace())
            return
        }
        switchRequest = request
        if (!request.hasWork) launchNativeSwitch(request, bring = false)
    }

    suspend fun revokeUnlinkedProRecovery(ownerId: String): Boolean = try {
        withContext(Dispatchers.IO) { startupJournal.suppressNativeRestores(listOf(ExportWorkspace.PRO to ownerId)) }
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) { false }

    suspend fun revokeWorkingOwner(ownerId: String): Boolean {
        val current = nativeActive ?: return revokeUnlinkedProRecovery(ownerId)
        val regularOwns = current.state.regular?.ownerId == ownerId
        val proOwns = current.state.pro?.let {
            (it.saveTarget.nativeOwnerId ?: (it.ownerId + "/" + it.saveTarget.workId)) == ownerId
        } == true
        if (!regularOwns && !proOwns) return revokeUnlinkedProRecovery(ownerId)
        val catalog = when (val recovered = nativeStore.recover()) {
            is NativeWorkResult.Ok -> recovered.value
            is NativeWorkResult.Failed -> return false
        }
        val currentRef = catalog.active?.ref?.takeIf { it.id == current.ref.id } ?: return false
        val result = nativeStore.delete(catalog.revision, currentRef)
        if (result !is NativeWorkResult.Ok) return false
        nativeCatalog = result.value
        nativeActive = null
        if (regularOwns && current.state.pro != null) {
            proDocument = ProDocument()
            proSession = ProWorkspaceSession()
        } else if (proOwns && current.state.regular != null) {
            closeCurrentPhoto(recoveryResolved = true)
        }
        return true
    }

    fun workingDrafts(mode: NativeWorkMode): List<Pair<String, String>> =
        nativeCatalog?.drafts.orEmpty().filter { mode in it.recoverableModes }.mapIndexed { index, draft ->
            val label = if (mode == NativeWorkMode.REGULAR) "Photo working draft" else "Pro working draft"
            draft.ref.id to (if (index == 0) label else "$label ${index + 1}")
        }

    fun catalogNamedOriginalError(reason: NativeWorkFailure): String =
        if (reason == NativeWorkFailure.STALE) "The saved project or Catalog original changed. Open the project again."
        else nativeWorkMessage(reason)

    suspend fun publishPreparedWork(work: NativeWorkPrepared, photo: PreparedRegularPhoto?,
        mode: NativeWorkMode, stillOwned: () -> Boolean,
        displaced: NativeWorkPrepared? = null, resume: NativeWorkRef? = null,
        catalogOriginal: CatalogNamedOriginal? = null, onAcknowledged: (() -> Unit)? = null,
        openedRegular: NativeRegularNamedOpen? = null
    ): Boolean {
        val catalog = when (val recovered = readNativeCatalogForTransition()) {
            is NativeWorkResult.Ok -> recovered.value
            is NativeWorkResult.Failed -> {
                nativeOpenError = nativeWorkMessage(recovered.reason)
                return false
            }
        }
        if (!stillOwned()) return false
        beforeNativeOpenPublication()
        if (!stillOwned()) return false
        suspend fun acknowledgeCatalogOriginal(request: CatalogNamedOriginal): NativeWorkResult<NativeWorkCatalog> {
            var result: NativeWorkResult<NativeWorkCatalog> = NativeWorkResult.Failed(NativeWorkFailure.STALE)
            // Keep the exact Catalog mapping authoritative through the native and named CAS.
            regularCatalogStore.withVerifiedSnapshot { current ->
                if (stillOwned() && current.identity == request.catalogIdentity &&
                    current.catalog.sourceAsset(request.asset.id) == request.asset) {
                    result = nativeStore.acknowledge(
                        catalog.revision, work, displaced, resume, mode,
                        openedRegular = NativeRegularNamedOpen(request.named, request.manifest)
                    )
                }
            }
            return result
        }

        suspend fun acknowledge(): Boolean =
            when (val saved = if (catalogOriginal == null) {
                nativeStore.acknowledge(catalog.revision, work, displaced, resume, mode,
                    openedRegular = openedRegular)
            } else acknowledgeCatalogOriginal(catalogOriginal)) {
                is NativeWorkResult.Failed -> {
                    if (openedRegular != null && saved.reason == NativeWorkFailure.STALE) {
                        if (stillOwned()) {
                            cancelDeparture()
                            nativeOpenError = "The saved project or current work changed. Open the project again."
                        }
                    } else {
                        nativeOpenError = if (catalogOriginal == null) nativeWorkMessage(saved.reason)
                            else catalogNamedOriginalError(saved.reason)
                    }
                    false
                }
                is NativeWorkResult.Ok -> {
                    onAcknowledged?.invoke()
                    nativeCatalog = saved.value
                    nativeActive = saved.value.active?.let { NativeWorkLoaded(it.ref, work.state) }
                    val remountProDraft = mode == NativeWorkMode.PRO && resume != null &&
                        work.state.pro?.let { it.ownerId == proSession.ownerId && it.settledContext != null } == true
                    applyNativeWork(work.stateForInstall(), photo)
                    // An explicit draft can restore only a view, with the same owner and edit revision.
                    if (remountProDraft) proMountGeneration++
                    workspaceNavigation = workspaceNavigation.open(mode.workspace())
                    true
                }
            }
        if (onAcknowledged == null && catalogOriginal == null && openedRegular == null) return acknowledge()
        // Finish installing work after the durable acknowledgement once publication starts.
        currentCoroutineContext().ensureActive()
        return withContext(NonCancellable) { acknowledge() }
    }

    fun eligibleCatalogNamedState(state: NativeWorkState, named: NamedProjectRef): NativeRegularState? {
        if (state.mode != NativeWorkMode.REGULAR || state.pro != null || state.link != null) return null
        val regular = state.regular ?: return null
        if (regular.savedRef != named || regular.precision == null ||
            !regular.sourceId.startsWith(CATALOG_SOURCE_PREFIX)) return null
        return when (regular.precisionFormat) {
            RegularPrecisionFormat.PNG16, RegularPrecisionFormat.TIFF16, RegularPrecisionFormat.DNG -> regular
            else -> null
        }
    }

    fun matchesCatalogNamedSource(regular: NativeRegularState, asset: RegularCatalog.SourceAsset): Boolean =
        regular.sourceId == CATALOG_SOURCE_PREFIX + asset.id && asset.precisionFormat == regular.precisionFormat &&
            regular.precision == asset.precisionIdentity() &&
            regular.uri.normalizeScheme() != Uri.parse(asset.uri).normalizeScheme()

    suspend fun findCatalogNamedOriginal(
        state: NativeWorkState, departure: PhotoDeparture, named: NamedProjectRef, manifest: NativeManifestRef
    ): CatalogNamedOriginal? {
        if (onDoneCollagePhoto != null) return null
        val regular = eligibleCatalogNamedState(state, named) ?: return null
        val assetId = runCatching { UUID.fromString(regular.sourceId.removePrefix(CATALOG_SOURCE_PREFIX)) }
            .getOrNull() ?: return null
        val snapshot = (regularCatalogStore.load() as? RegularCatalogStore.Result.Ok)?.value ?: return null
        val identity = snapshot.identity ?: return null
        val asset = snapshot.catalog.sourceAsset(assetId)?.takeIf { matchesCatalogNamedSource(regular, it) }
            ?: return null
        return CatalogNamedOriginal(departure, named, manifest, identity, asset)
    }

    suspend fun prepareMountedCanonNamedPhoto(
        state: NativeWorkState, named: NamedProjectRef, departure: PhotoDeparture
    ): PreparedRegularPhoto? {
        if (onDoneCollagePhoto != null || departure.kind != PhotoDepartureKind.OPEN_PROJECT ||
            !isStandaloneRegular(state)) return null
        val regular = state.regular ?: return null
        val expected = regular.precision ?: return null
        if (regular.savedRef != named || regular.precisionFormat != RegularPrecisionFormat.CANON_450D_CR2 ||
            regular.document.precisionLens.calibrationProfile == null ||
            regular.sourceId.startsWith(CATALOG_SOURCE_PREFIX) ||
            regular.uri.authority == context.packageName + ".nativework") return null
        val camera = precisionSource as? RegularRawCameraSource ?: return null
        if (camera.format != regular.precisionFormat || camera.identity != expected) return null
        val neutral = original ?: return null
        val edited = previewState.processed ?: return null
        if (neutral === edited || neutral.config != Bitmap.Config.ARGB_8888 ||
            edited.config != Bitmap.Config.ARGB_8888) return null
        val dimensions = expected.width to expected.height
        val stamp = PreviewStamp(neutral, regular.document)

        fun ownsPreview(): Boolean {
            val current = standaloneRegularRoot()?.state?.regular ?: return false
            return nativeReady && workspaceNavigation.current == WorkspaceMode.PHOTO &&
                pendingDeparture == departure && departureOwned(departure) && selectedProject == named &&
                current.sourceId == regular.sourceId && current.sourceRevision == regular.sourceRevision &&
                current.uri == regular.uri && current.precision == expected &&
                current.precisionFormat == regular.precisionFormat &&
                sourceUri == regular.uri && precisionSource === camera && sourceSize == dimensions &&
                document == regular.document && !compare && outputProof == null &&
                !widePreviewRequested && !hdrPreviewRequested &&
                original === neutral && previewState.processed === edited && previewState.processedStamp == stamp &&
                !neutral.isRecycled && !edited.isRecycled
        }

        if (!ownsPreview()) return null
        withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            val input = resolver.openInputStream(regular.uri) ?: throw IOException("The RAW original is unavailable.")
            input.use { RegularPrecisionSource.verifyOriginal(it, expected) { job.ensureActive() } }
        }
        if (!ownsPreview()) return null

        // The staged open can be discarded independently of the still-mounted editor.
        var neutralCopy: Bitmap? = null
        var editedCopy: Bitmap? = null
        try {
            withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                job.ensureActive()
                neutralCopy = neutral.copy(Bitmap.Config.ARGB_8888, false)
                if (neutralCopy != null) {
                    job.ensureActive()
                    editedCopy = edited.copy(Bitmap.Config.ARGB_8888, false)
                }
            }
            if (!ownsPreview()) return null
            val bitmap = neutralCopy ?: return null
            val preview = editedCopy ?: return null
            val prepared = PreparedRegularPhoto(bitmap, dimensions, preview, camera)
            neutralCopy = null
            editedCopy = null
            return prepared
        } finally {
            neutralCopy?.recycle()
            editedCopy?.recycle()
        }
    }

    suspend fun prepareMountedCanon40dNamedPhoto(
        state: NativeWorkState, named: NamedProjectRef, departure: PhotoDeparture,
        onPreparationStage: ((String) -> Unit)?
    ): PreparedRegularPhoto? {
        if (onDoneCollagePhoto != null || departure.kind != PhotoDepartureKind.OPEN_PROJECT ||
            !isStandaloneRegular(state)) return null
        val regular = state.regular ?: return null
        val expected = regular.precision ?: return null
        val calibration = regular.document.precisionLens.calibrationProfile ?: return null
        if (regular.savedRef != named || regular.precisionFormat != RegularPrecisionFormat.CANON_40D_CR2 ||
            !calibration.matchesSource(regular.precisionFormat, expected) ||
            regular.sourceId.startsWith(CATALOG_SOURCE_PREFIX) ||
            regular.uri.authority == context.packageName + ".nativework") return null
        val camera = precisionSource as? RegularRawCameraSource ?: return null
        if (camera.format != regular.precisionFormat || camera.identity != expected) return null
        val dimensions = expected.width to expected.height

        fun ownsSource(): Boolean {
            val current = standaloneRegularRoot()?.state?.regular ?: return false
            return nativeReady && workspaceNavigation.current == WorkspaceMode.PHOTO &&
                pendingDeparture == departure && departureOwned(departure) && selectedProject == named &&
                current.sourceId == regular.sourceId && current.sourceRevision == regular.sourceRevision &&
                current.uri == regular.uri && current.precision == expected &&
                current.precisionFormat == regular.precisionFormat &&
                sourceUri == regular.uri && precisionSource === camera && sourceSize == dimensions
        }

        fun requireSourceOwner() {
            if (!ownsSource()) throw CancellationException("The named photo no longer owns this source.")
        }

        suspend fun revalidateSource(started: String, verified: String) {
            requireSourceOwner()
            onPreparationStage?.invoke(started)
            withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                val input = resolver.openInputStream(regular.uri) ?: throw IOException("The RAW original is unavailable.")
                input.use { RegularPrecisionSource.verifyOriginal(it, expected) { job.ensureActive() } }
            }
            requireSourceOwner()
            onPreparationStage?.invoke(verified)
        }

        if (!ownsSource()) return null
        var photo: PreparedRegularPhoto? = null
        var transferred = false
        try {
            revalidateSource("40D mounted original verification started", "40D mounted original verified")
            // Reuse only the decoded source. The named recipe owns two freshly made previews.
            photo = prepareDecodedPrecisionPhoto(context, camera, regular.document, onPreparationStage)
            revalidateSource("40D mounted original recheck started", "40D mounted original rechecked")
            transferred = true
            return photo
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            requireSourceOwner()
            throw failure
        } finally {
            if (!transferred) photo?.discard()
        }
    }

    suspend fun prepareNamedWorkspace(
        manifest: NativeManifestRef, named: NamedProjectRef,
        regularDeparture: PhotoDeparture? = null,
        onSourceUnavailable: suspend (NativeWorkState) -> Unit = {}
    ): PreparedNamedWorkspace? {
        val mounted40dObserver = onNativeRestoreStage?.takeIf {
            regularDeparture?.kind == PhotoDepartureKind.OPEN_PROJECT && onDoneCollagePhoto == null &&
                precisionSource?.format == RegularPrecisionFormat.CANON_40D_CR2 &&
                document.precisionLens.calibrationProfile != null
        }
        mounted40dObserver?.invoke("40D named manifest load started")
        val recovered = when (val loaded = nativeStore.loadNamed(manifest, named)) {
            is NativeWorkResult.Ok -> loaded.value
            is NativeWorkResult.Failed -> {
                nativeOpenError = nativeWorkMessage(loaded.reason)
                return null
            }
        }
        val named40dObserver = mounted40dObserver?.takeIf {
            isStandaloneRegular(recovered) && recovered.regular?.let { regular ->
                regular.savedRef == named && regular.precisionFormat == RegularPrecisionFormat.CANON_40D_CR2 &&
                    regular.document.precisionLens.calibrationProfile != null
            } == true
        }
        named40dObserver?.invoke("40D named manifest loaded")
        val prepared = when (val result = nativeStore.prepare(recovered)) {
            is NativeWorkResult.Ok -> result.value
            is NativeWorkResult.Failed -> {
                nativeOpenError = nativeWorkMessage(result.reason)
                return null
            }
        }
        var photo: PreparedRegularPhoto? = null
        var transferred = false
        try {
            named40dObserver?.invoke("40D named work staged")
            photo = regularDeparture?.let {
                prepareMountedCanonNamedPhoto(prepared.state, named, it)
                    ?: prepareMountedCanon40dNamedPhoto(prepared.state, named, it, named40dObserver)
            } ?: run {
                named40dObserver?.invoke("40D named full preparation started")
                prepareNativePhoto(prepared.state, recoveredOwner = true, onPreparationStage = named40dObserver)
            }
            named40dObserver?.invoke("40D named photo prepared")
            val result = PreparedNamedWorkspace(named, prepared, photo)
            transferred = true
            return result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            nativeOpenError = "There is not enough memory to open this saved work."
            return null
        } catch (_: Exception) {
            nativeOpenError = "A source for this saved work is unavailable."
            onSourceUnavailable(prepared.state)
            return null
        } finally {
            if (!transferred) {
                photo?.discard()
                withContext(NonCancellable) { nativeStore.release(prepared) }
            }
        }
    }

    fun ownsCatalogNamedOriginal(request: CatalogNamedOriginal): Boolean =
        catalogNamedOriginal === request && pendingDeparture == request.departure &&
            departureOwned(request.departure) && selectedProject == request.named &&
            workspaceNavigation.current == WorkspaceMode.PHOTO

    fun openCatalogNamedOriginal(request: CatalogNamedOriginal) {
        if (busy || !ownsCatalogNamedOriginal(request)) return
        operationBusy = true
        nativeOpenError = null
        scope.launch {
            var prepared: NativeWorkPrepared? = null
            var photo: PreparedRegularPhoto? = null
            try {
                val recovered = when (val result = nativeStore.loadNamed(request.manifest, request.named)) {
                    is NativeWorkResult.Ok -> result.value
                    is NativeWorkResult.Failed -> {
                        if (ownsCatalogNamedOriginal(request)) nativeOpenError = catalogNamedOriginalError(result.reason)
                        return@launch
                    }
                }
                val regular = eligibleCatalogNamedState(recovered, request.named)
                    ?.takeIf { matchesCatalogNamedSource(it, request.asset) }
                if (!ownsCatalogNamedOriginal(request)) return@launch
                if (regular == null) {
                    nativeOpenError = catalogNamedOriginalError(NativeWorkFailure.STALE)
                    return@launch
                }
                val uri = Uri.parse(request.asset.uri).normalizeScheme()
                val original = withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    val stream = resolver.openInputStream(uri) ?: throw IOException("Catalog original unavailable.")
                    stream.use { request.asset.openPrecision(it) { job.ensureActive() } }
                }
                if (!ownsCatalogNamedOriginal(request)) return@launch
                photo = prepareDecodedPrecisionPhoto(context, original, regular.document)
                val revised = recovered.copy(regular = regular.copy(uri = uri))
                val staged = when (val result = nativeStore.prepare(revised)) {
                    is NativeWorkResult.Ok -> result.value
                    is NativeWorkResult.Failed -> {
                        if (ownsCatalogNamedOriginal(request)) nativeOpenError = nativeWorkMessage(result.reason)
                        return@launch
                    }
                }
                prepared = staged
                if (publishPreparedWork(staged, photo, NativeWorkMode.REGULAR,
                        stillOwned = { ownsCatalogNamedOriginal(request) }, catalogOriginal = request)) {
                    photo = null
                    cancelDeparture()
                    notice = "Saved project opened with the verified Catalog original."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                if (ownsCatalogNamedOriginal(request)) {
                    nativeOpenError = "There is not enough memory to open this saved work."
                }
            } catch (_: Exception) {
                if (ownsCatalogNamedOriginal(request)) nativeOpenError = "The Catalog original could not be verified."
            } finally {
                photo?.discard()
                try {
                    withContext(NonCancellable) { prepared?.let { nativeStore.release(it) } }
                } finally {
                    operationBusy = false
                }
            }
        }
    }

    fun ownsDraftOriginal(request: RegularDraftOriginalRequest): Boolean =
        draftOriginalRequest === request && request.ownsEditor() &&
            nativeCatalog?.drafts?.any { it.ref == request.ref } == true

    fun openWorkingDraft(id: String, mode: NativeWorkMode, pending: PhotoDeparture? = null, alias: Uri? = null) {
        if (busy || switchBusy || switchRequest != null) return
        val selected = nativeCatalog?.drafts?.firstOrNull { it.ref.id == id && mode in it.recoverableModes }
            ?: return
        val originalRequest = alias?.let {
            draftOriginalRequest?.takeIf { it.ref == selected.ref && ownsDraftOriginal(it) } ?: return
        }
        if (mode == NativeWorkMode.PRO && !proSession.isCheckpointReadyFor(proDocument)) return
        val current = captureNativeWork(mode)
        val previousOwner = photoOwnerId
        val previousRevision = contentRevision
        val previousPro = proSession
        operationBusy = true
        scope.launch {
            var photo: PreparedRegularPhoto? = null
            var activeLease: NativeWorkPrepared? = null
            var displacedLease: NativeWorkPrepared? = null
            var originalGrant: ProLinkGrantLeases.Lease? = null
            try {
                fun ownsRequest() = workspaceNavigation.current == mode.workspace() &&
                    previousOwner == photoOwnerId && previousRevision == contentRevision &&
                    previousPro.ownerId == proSession.ownerId &&
                    previousPro.contentRevision == proSession.contentRevision && ownsProSource(current) &&
                    (pending == null || pendingDeparture == pending && departureOwned(pending)) &&
                    (originalRequest == null || ownsDraftOriginal(originalRequest))
                val loaded = when (val result = nativeStore.load(selected.ref)) {
                    is NativeWorkResult.Ok -> result.value
                    is NativeWorkResult.Failed -> {
                        nativeOpenError = nativeWorkMessage(result.reason)
                        return@launch
                    }
                }
                val state = loaded.state.copy(mode = mode)
                val recoverable = state.regular?.takeIf {
                    isStandaloneRegular(state) &&
                        (it.ordinaryOriginalProof != null ||
                            it.precision != null && it.precisionFormat.supportsWorkingProfile()) &&
                        !it.sourceId.startsWith(CATALOG_SOURCE_PREFIX) &&
                        it.uri.authority != context.packageName + ".nativework"
                }
                val originalFormat = recoverable?.takeIf { it.precision != null }?.precisionFormat
                val sourceState = if (alias == null) state else {
                    if (recoverable == null || originalRequest == null ||
                        originalRequest.format != originalFormat || !ownsRequest()) return@launch
                    val uri = alias.normalizeScheme()
                    withContext(Dispatchers.IO) { originalGrant = holdRegularOriginalGrant(resolver, uri) }
                    if (!ownsRequest()) return@launch
                    state.copy(regular = recoverable.copy(uri = uri))
                }
                val prepared = when (val result = nativeStore.prepare(sourceState)) {
                    is NativeWorkResult.Ok -> result.value.also { activeLease = it }
                    is NativeWorkResult.Failed -> {
                        nativeOpenError = nativeWorkMessage(result.reason)
                        return@launch
                    }
                }
                try {
                    photo = prepareNativePhoto(prepared.state, recoveredOwner = true)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (!ownsRequest()) return@launch
                    if (alias == null && pending != null && recoverable != null) {
                        draftOriginalRequest = RegularDraftOriginalRequest(selected.ref, originalFormat,
                            pending, ::ownsRequest)
                    }
                    nativeOpenError = if (alias == null) "A source for this working draft is unavailable."
                    else "The file could not be verified as the exact original. The draft is still saved."
                    return@launch
                }
                val displaced = if (pending?.discard == true || current.id == selected.ref.id ||
                    current.regular == null && current.pro == null) null
                else when (val result = nativeStore.prepare(current)) {
                    is NativeWorkResult.Ok -> result.value.also { displacedLease = it }
                    is NativeWorkResult.Failed -> {
                        nativeOpenError = nativeWorkMessage(result.reason)
                        return@launch
                    }
                }
                if (publishPreparedWork(prepared, photo, mode, ::ownsRequest, displaced, selected.ref,
                        onAcknowledged = originalGrant?.let { it::adopted })) {
                    photo = null
                    cancelDeparture()
                    if (alias != null) notice = "Original relinked. Working draft restored."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                nativeOpenError = "There is not enough memory to open this working draft."
            } catch (_: Exception) {
                nativeOpenError = "A source for this working draft is unavailable."
            } finally {
                photo?.discard()
                try {
                    withContext(NonCancellable) {
                        withContext(Dispatchers.IO) { originalGrant?.close() }
                        activeLease?.let { nativeStore.release(it) }
                        displacedLease?.let { nativeStore.release(it) }
                    }
                } finally {
                    operationBusy = false
                }
            }
        }
    }

    suspend fun awaitProWorkingSave(
        written: NativeWorkState,
        saved: NamedProjectRef,
        mounted: ProWorkspaceSession
    ): NativeWorkFailure? {
        val previous = standaloneRegularWriter.withLock { nativeActive } ?: return NativeWorkFailure.STALE
        val activePro = previous.state.pro ?: return NativeWorkFailure.STALE
        val authored = requireNotNull(written.pro)
        if (workspaceNavigation.current != WorkspaceMode.PRO || proWorkingSaveReceipt != null ||
            previous.ref.id != written.id || previous.state.mode != NativeWorkMode.PRO ||
            previous.state.regular != null || previous.state.link != null ||
            activePro.ownerId != authored.ownerId || activePro.saveTarget.workId != authored.saveTarget.workId ||
            activePro.nativeOwnerKey() != authored.nativeOwnerKey() ||
            proDocument !== authored.document || proSession != mounted ||
            !mounted.isCheckpointReadyFor(proDocument) ||
            mounted.ownerId != authored.ownerId || mounted.saveTarget.workId != authored.saveTarget.workId ||
            mounted.nativeOwnerKey() != authored.nativeOwnerKey() ||
            mounted.contentRevision != authored.contentRevision || mounted.sourceRevision != authored.sourceRevision ||
            mounted.saveTarget.savedRef != saved ||
            mounted.baselines[mounted.saveTarget.workId]?.savedDocument != authored.document) {
            return NativeWorkFailure.STALE
        }
        val expected = captureNativeWork(NativeWorkMode.PRO)
        if (previous.state == expected) return null
        val receipt = ProWorkingSaveReceipt(expected)
        proWorkingSaveReceipt = receipt
        return try {
            receipt.result.await()
        } finally {
            if (proWorkingSaveReceipt === receipt) proWorkingSaveReceipt = null
        }
    }

    suspend fun saveCapturedPro(
        intent: ProjectSaveIntent,
        captured: ProDocument,
        session: ProWorkspaceSession
    ): ProNamedSaveOutcome {
        val (previous, work) = withContext(Dispatchers.Main.immediate) {
            val previous = nativeActive?.state?.takeIf {
                it.pro?.nativeOwnerKey() == session.nativeOwnerKey()
            }
            val state = previous?.let { captureNativeWork(NativeWorkMode.PRO) }
            val expected = state?.pro?.takeIf {
                ownsProCapture(captured, session) &&
                    it.nativeOwnerKey() == session.nativeOwnerKey() &&
                    it.ownerId == session.ownerId && it.saveTarget.workId == session.saveTarget.workId &&
                    it.contentRevision == session.contentRevision && it.sourceRevision == session.sourceRevision &&
                    it.document === captured
            }
            previous to if (expected == null) null else checkNotNull(state).copy(
                pro = expected.copy(reset = session.resetDocument, selectedLayer = session.selectedLayer,
                    saveTarget = session.saveTarget, baselines = session.baselines, history = session.history,
                    settledContext = settledProView(session, captured)))
        }
        if (previous == null) return withContext(Dispatchers.IO) {
            ProNamedSaveOutcome(ProStore.saveNamed(context, intent, captured, session.resetDocument))
        }
        if (work == null) return ProNamedSaveOutcome(ProjectSaveResult.Rejected(ProjectSaveFailure.TARGET_CHANGED))
        val saved = when (val prepared = nativeStore.prepare(work)) {
            is NativeWorkResult.Ok -> try { nativeStore.saveNamed(intent, prepared.value) }
                finally { nativeStore.release(prepared.value) }
            is NativeWorkResult.Failed -> ProjectSaveResult.Rejected(ProjectSaveFailure.STORAGE_FAILURE)
        }
        if (saved !is ProjectSaveResult.Saved) return ProNamedSaveOutcome(saved)
        withContext(Dispatchers.Main.immediate) { markLinkedRegularClean(work.regular) }
        val standalone = previous.id == work.id && previous.mode == NativeWorkMode.PRO &&
            previous.regular == null && previous.link == null && work.regular == null && work.link == null
        return if (standalone) {
            ProNamedSaveOutcome(saved) { mounted ->
                withContext(Dispatchers.Main.immediate) { awaitProWorkingSave(work, saved.project, mounted) }
            }
        } else ProNamedSaveOutcome(saved)
    }

    fun closeStandaloneRegular(
        root: NativeWorkLoaded,
        delete: Boolean = false,
        stillOwned: () -> Boolean,
        onFailure: (NativeWorkFailure) -> Unit
    ) {
        operationBusy = true
        scope.launch {
            try {
                val owner = requireNotNull(root.state.regular).ownerId
                val failed = commitStandaloneRoot(root.ref.id, stillOwned,
                    write = { catalog ->
                        when {
                            !suppressStandalonePhotoRestore(owner) ->
                                NativeWorkResult.Failed(NativeWorkFailure.STORAGE)
                            delete -> nativeStore.delete(catalog.revision, requireNotNull(catalog.active).ref,
                                clearRoute = true)
                            else -> nativeStore.acknowledge(catalog.revision, null, route = null)
                        }
                    },
                    onCommitted = {
                        nativeActive = null
                        closeCurrentPhoto(recoveryResolved = true)
                    })
                if (failed != null && stillOwned()) onFailure(failed)
            } finally {
                operationBusy = false
            }
        }
    }

    fun retainRegularOnDeparture(pending: PhotoDeparture, move: () -> Unit) {
        fun finish() {
            cancelDeparture()
            move()
        }

        val root = standaloneRegularRoot()
        if (root == null) {
            if (commitDiscard(pending)) finish()
            return
        }
        val current = captureNativeWork(NativeWorkMode.REGULAR)
        if (!pending.discard && current == root.state) {
            finish()
            return
        }
        val regular = requireNotNull(current.regular)
        val next = if (pending.discard) current.copy(regular = regular.copy(
            document = regular.clean, history = EditHistory(), contentRevision = contentRevision + 1L,
            viewport = regular.viewport?.let { view ->
                view.copy(frameControl = view.frameControl.takeIf { regular.clean.creative.frame != null })
            }
        )) else current
        fun stillOwned() = pendingDeparture == pending && departureOwned(pending)
        fun fail(reason: NativeWorkFailure) {
            if (!stillOwned()) return
            if (pending.discard) showRegularExit = true else cancelDeparture()
            notice = nativeWorkMessage(reason)
        }

        operationBusy = true
        scope.launch {
            var staged: NativeWorkPrepared? = null
            try {
                val work = when (val result = nativeStore.prepare(next)) {
                    is NativeWorkResult.Ok -> result.value.also { staged = it }
                    is NativeWorkResult.Failed -> {
                        fail(result.reason)
                        return@launch
                    }
                }
                val failed = commitStandaloneRoot(root.ref.id, ::stillOwned,
                    write = { catalog ->
                        if (pending.discard && !suppressStandalonePhotoRestore(regular.ownerId))
                            NativeWorkResult.Failed(NativeWorkFailure.STORAGE)
                        else nativeStore.acknowledge(catalog.revision, work)
                    },
                    onCommitted = { catalog ->
                        nativeActive = NativeWorkLoaded(requireNotNull(catalog.active).ref, work.state)
                        if (pending.discard) commitDiscard(pending, recoveryResolved = true)
                        finish()
                    })
                if (failed != null) fail(failed)
            } finally {
                try {
                    withContext(NonCancellable) { staged?.let { nativeStore.release(it) } }
                } finally {
                    operationBusy = false
                }
            }
        }
    }

    continueDeparture = continuation@{
        val pending = pendingDeparture ?: return@continuation
        if (!departureOwned(pending)) { cancelDeparture(); return@continuation }
        showRegularExit = false
        when (pending.kind) {
            PhotoDepartureKind.CLOSE -> {
                val root = standaloneRegularRoot()
                if (root == null) closeCurrentPhoto()
                else closeStandaloneRegular(root,
                    stillOwned = { pendingDeparture == pending && departureOwned(pending) },
                    onFailure = {
                        if (pending.discard) showRegularExit = true else cancelDeparture()
                        notice = nativeWorkMessage(it)
                    })
            }
            PhotoDepartureKind.BACK -> retainRegularOnDeparture(pending, ::leaveWorkspace)
            PhotoDepartureKind.WORKSPACE -> {
                val target = pending.workspace ?: return@continuation
                retainRegularOnDeparture(pending) { workspaceNavigation = workspaceNavigation.open(target) }
            }
            PhotoDepartureKind.PICK_PHOTO, PhotoDepartureKind.PICK_PRECISION, PhotoDepartureKind.PICK_HDR_PQ,
            PhotoDepartureKind.PICK_DNG, PhotoDepartureKind.PICK_TIFF,
            PhotoDepartureKind.PICK_NEF, PhotoDepartureKind.PICK_NIKON_D2H,
            PhotoDepartureKind.PICK_CANON_350D, PhotoDepartureKind.PICK_CANON_400D, PhotoDepartureKind.PICK_CANON_450D,
            PhotoDepartureKind.PICK_CANON_40D, PhotoDepartureKind.PICK_CANON_30D,
            PhotoDepartureKind.PICK_CANON_1000D, PhotoDepartureKind.PICK_CANON_20D, PhotoDepartureKind.PICK_CANON_500D,
            PhotoDepartureKind.PICK_SONY_A7S_III -> photoPickerToken = pending.token
            PhotoDepartureKind.MERGE_HDR -> hdrMergeToken = pending.token
            PhotoDepartureKind.STACK_FOCUS -> focusStackToken = pending.token
            PhotoDepartureKind.STITCH_PANORAMA -> panoramaToken = pending.token
            PhotoDepartureKind.OPEN_PROJECT -> {
                val loadingNotice = "Reading saved projects…"
                notice = loadingNotice
                operationBusy = true
                scope.launch {
                    val projects = withContext(Dispatchers.IO) { ProjectStore.listMetadata(context) }
                    operationBusy = false
                    if (notice == loadingNotice) notice = ""
                    if (pendingDeparture != pending || !departureOwned(pending)) return@launch
                    if (projects == null) {
                        cancelDeparture()
                        notice = "Could not read saved projects. Your photo is unchanged."
                    } else {
                        savedProjects = projects
                        selectedProject = null
                        showProjects = true
                    }
                }
            }
            PhotoDepartureKind.REPLACE_PHOTO -> pending.replacement?.let { openPreparedPhoto(it) }
        }
    }

    requestDeparture = request@{ kind, mode, candidate ->
        if (busy || exporting || pendingDeparture != null || switchRequest != null || cancelDraft()) return@request
        val pending = PhotoDeparture(WorkspaceOperationToken(photoOwnerId, contentRevision),
            kind, mode, candidate)
        pendingDeparture = pending
        if (isPhotoDirty()) showRegularExit = true else continueDeparture()
    }

    requestWorkspaceChange = changeWorkspace@{ mode ->
        if (!mode.available || busy || exporting) return@changeWorkspace
        if (onDoneCollagePhoto != null) {
            if (onRequestCollageWorkspace == null || cancelDraft()) return@changeWorkspace
            if (isPhotoDirty()) {
                tileExit = captureCollageTileApplyTarget()?.let { CollageTileApplyAction.Exit(it, mode) }
            } else onRequestCollageWorkspace(mode, null)
            return@changeWorkspace
        }
        if (mode == workspaceNavigation.current) return@changeWorkspace
        if (mode == WorkspaceMode.PRO && workspaceNavigation.current == WorkspaceMode.PHOTO) {
            requestNativeSwitch(NativeWorkMode.PRO)
        } else if (mode == WorkspaceMode.PHOTO && workspaceNavigation.current == WorkspaceMode.PRO) {
            requestNativeSwitch(NativeWorkMode.REGULAR)
        } else if (workspaceNavigation.current != WorkspaceMode.PHOTO) {
            if (mode == WorkspaceMode.PHOTO && workspaceNavigation.previewBack() == WorkspaceMode.PHOTO) {
                leaveWorkspace()
            } else workspaceNavigation = workspaceNavigation.open(mode)
        } else {
            requestDeparture(PhotoDepartureKind.WORKSPACE, mode, null)
        }
    }

    performPhotoSave = save@{ intent ->
        if (busy || exporting || gestureStart != null || switchRequest != null) return@save
        val uri = sourceUri ?: return@save
        val linked = if (precisionSource != null) captureNativeWork(NativeWorkMode.REGULAR)
        else nativeActive?.state?.takeIf {
            it.regular?.ownerId == photoOwnerId && standaloneRegularRoot() == null
        }?.let { captureNativeWork(NativeWorkMode.REGULAR) }
        val capturedDocument = document
        val capturedProof = collageSourceIdentity.takeIf {
            linked == null && standaloneRegularRoot()?.state?.regular?.uri == uri &&
                catalogIdentity == null && uri.authority != context.packageName + ".nativework"
        }
        val capturedOwner = photoOwnerId
        val capturedRevision = contentRevision
        val capturedDeparture = pendingDeparture
        val capturedUiEpoch = photoUiEpoch
        projectSaveError = null
        operationBusy = true
        scope.launch {
            val result = if (linked == null) withContext(Dispatchers.IO) {
                savePhotoProject?.invoke(context, intent, uri, capturedDocument)
                    ?: ProjectStore.saveNamed(context, intent, uri, capturedDocument,
                        ordinaryOriginalProof = capturedProof)
            } else when (val prepared = nativeStore.prepare(linked)) {
                is NativeWorkResult.Ok -> try { nativeStore.saveNamed(intent, prepared.value) }
                    finally { nativeStore.release(prepared.value) }
                is NativeWorkResult.Failed -> ProjectSaveResult.Rejected(ProjectSaveFailure.STORAGE_FAILURE)
            }
            operationBusy = false
            if (photoOwnerId != capturedOwner) return@launch
            when (result) {
                is ProjectSaveResult.Saved -> {
                    activePhotoProject = result.project
                    // This native save baseline is deliberately independent of
                    // tileEntryBaseline: standalone Save does not Apply a tile.
                    baselineUri = uri.toString()
                    baselineDocument = capturedDocument
                    markLinkedProClean(linked?.pro)
                    if (photoUiEpoch != capturedUiEpoch) return@launch
                    showSaveProject = false
                    photoCollision = null
                    photoRetryIntent = null
                    photoSaveRecoveryReason = null
                    notice = "Project saved on your phone"
                    if (capturedDeparture != null && pendingDeparture == capturedDeparture &&
                        capturedRevision == contentRevision && document == capturedDocument) {
                        continueDeparture()
                    } else if (capturedDeparture != null) cancelDeparture()
                }
                is ProjectSaveResult.Exists -> if (photoUiEpoch == capturedUiEpoch) photoCollision = result.project
                is ProjectSaveResult.Rejected -> if (photoUiEpoch == capturedUiEpoch) {
                    val reason = result.reason
                    projectSaveError = when (reason) {
                        ProjectSaveFailure.TOO_LARGE ->
                            "This photo project exceeds the save limit. Undo or simplify some edits before saving again. Your edits remain open."
                        ProjectSaveFailure.INVALID_DOCUMENT ->
                            "This photo source cannot be saved as an editable project. Use a supported photo source for a new save. Your edits remain open."
                        ProjectSaveFailure.FULL ->
                            "All saved photo project slots are used. Free a slot before saving a new project. Your edits remain open."
                        else -> "Could not save project (" + reason.name.lowercase().replace('_', ' ') +
                            "). Your edits remain open."
                    }
                    if (reason == ProjectSaveFailure.INVALID_NAME && intent !is ProjectSaveIntent.Create) {
                        photoSaveAs = true
                        draftName = ""
                    }
                    showSaveProject = reason == ProjectSaveFailure.INVALID_NAME ||
                        (intent is ProjectSaveIntent.Create && reason == ProjectSaveFailure.STORAGE_FAILURE)
                    photoRetryIntent = intent.takeUnless { showSaveProject }
                    photoSaveRecoveryReason = reason.takeUnless { showSaveProject }
                }
            }
        }
    }

    // Recovery offers a replacement only for an identified ordinary-original problem.
    suspend fun ordinaryOriginalUnavailable(uri: Uri, failure: Exception): Boolean {
        // An expected ProMaskSource length never exceeds its read cap.
        if (failure is ProMaskSource.Changed || failure is ProMaskSource.TooLarge) return true
        if (failure !is FileNotFoundException && failure !is SecurityException &&
            failure.javaClass != IOException::class.java) return false
        return withContext(Dispatchers.IO) {
            val source = try {
                resolver.openAssetFileDescriptor(uri, "r")
            } catch (_: FileNotFoundException) {
                null
            } catch (_: SecurityException) {
                null
            }
            val unavailable = try {
                source?.use { descriptor ->
                    descriptor.createInputStream().use { input -> input.read() == -1 }
                } ?: true
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            }
            currentCoroutineContext().ensureActive()
            unavailable
        }
    }

    fun ownsActiveOriginal(request: RegularActiveOriginalRequest): Boolean {
        val catalog = nativeCatalog ?: return false
        return activeOriginalRequest === request && nativeReady &&
            catalog.active?.ref == request.ref && catalog.revision == request.catalogRevision &&
            request.editor.ownerId == photoOwnerId && request.editor.contentRevision == contentRevision &&
            nativeActive == null && sourceUri == null && pendingDeparture == null &&
            switchRequest == null && !switchBusy && workspaceNavigation.current == WorkspaceMode.PHOTO
    }

    suspend fun checkActiveOriginalCatalog(request: RegularActiveOriginalRequest): Boolean {
        if (!ownsActiveOriginal(request) || activeOriginalStatus == RegularActiveOriginalStatus.STALE) return false
        val result = nativeStore.recover()
        if (!ownsActiveOriginal(request)) return false
        activeOriginalStatus = when (result) {
            is NativeWorkResult.Ok -> {
                if (result.value.revision == request.catalogRevision && result.value.active?.ref == request.ref) {
                    return true
                }
                RegularActiveOriginalStatus.STALE
            }
            is NativeWorkResult.Failed -> RegularActiveOriginalStatus.UNAVAILABLE
        }
        return false
    }

    fun restoreActiveOriginal(request: RegularActiveOriginalRequest, selectedUri: Uri) {
        if (busy || !ownsActiveOriginal(request) || activeOriginalStatus == RegularActiveOriginalStatus.STALE) return
        val uri = selectedUri.normalizeScheme()
        if (uri.scheme != "content" || uri.authority.isNullOrBlank()) {
            activeOriginalStatus = RegularActiveOriginalStatus.WRONG_FILE
            return
        }
        operationBusy = true
        scope.launch {
            var unownedPhoto: PreparedRegularPhoto? = null
            var stage: NativeWorkPrepared? = null
            var grant: ProLinkGrantLeases.Lease? = null
            try {
                if (!checkActiveOriginalCatalog(request)) return@launch
                val loaded = when (val result = nativeStore.load(request.ref)) {
                    is NativeWorkResult.Ok -> result.value
                    is NativeWorkResult.Failed -> {
                        if (ownsActiveOriginal(request)) {
                            activeOriginalStatus = if (result.reason == NativeWorkFailure.STALE) {
                                RegularActiveOriginalStatus.STALE
                            } else RegularActiveOriginalStatus.UNAVAILABLE
                        }
                        return@launch
                    }
                }
                if (!ownsActiveOriginal(request)) return@launch
                val regular = requireNotNull(loaded.state.regular)
                val rebound = loaded.state.copy(regular = regular.copy(uri = uri))
                withContext(Dispatchers.IO) { grant = holdRegularOriginalGrant(resolver, uri) }
                if (!ownsActiveOriginal(request)) return@launch
                val photo = try {
                    requireNotNull(prepareNativePhoto(rebound))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    val wrongFile = ordinaryOriginalUnavailable(uri, failure)
                    if (ownsActiveOriginal(request)) {
                        activeOriginalStatus = if (wrongFile) RegularActiveOriginalStatus.WRONG_FILE
                        else RegularActiveOriginalStatus.UNAVAILABLE
                    }
                    return@launch
                }
                unownedPhoto = photo
                if (!checkActiveOriginalCatalog(request)) return@launch
                val prepared = when (val result = nativeStore.prepare(rebound)) {
                    is NativeWorkResult.Ok -> result.value.also { stage = it }
                    is NativeWorkResult.Failed -> {
                        if (ownsActiveOriginal(request)) activeOriginalStatus = RegularActiveOriginalStatus.UNAVAILABLE
                        return@launch
                    }
                }
                if (!ownsActiveOriginal(request)) return@launch
                beforeNativeOpenPublication()
                val failed = commitStandaloneRoot(request.ref.id, { ownsActiveOriginal(request) },
                    write = { catalog ->
                        if (catalog.revision != request.catalogRevision || catalog.active?.ref != request.ref) {
                            NativeWorkResult.Failed(NativeWorkFailure.STALE)
                        } else nativeStore.acknowledge(request.catalogRevision, prepared)
                    },
                    onCommitted = { catalog ->
                        grant?.adopted()
                        applyNativeWork(prepared.stateForInstall(), photo)
                        unownedPhoto = null
                        nativeActive = NativeWorkLoaded(requireNotNull(catalog.active).ref, prepared.state)
                        activeOriginalRequest = null
                        activeOriginalPicker = null
                        notice = "Original relinked. Working photo restored."
                    })
                if (failed != null && ownsActiveOriginal(request)) {
                    activeOriginalStatus = if (failed == NativeWorkFailure.STALE) RegularActiveOriginalStatus.STALE
                    else RegularActiveOriginalStatus.UNAVAILABLE
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                if (ownsActiveOriginal(request)) activeOriginalStatus = RegularActiveOriginalStatus.LOW_MEMORY
            } catch (_: Exception) {
                if (ownsActiveOriginal(request)) activeOriginalStatus = RegularActiveOriginalStatus.UNAVAILABLE
            } finally {
                try {
                    unownedPhoto?.discard()
                } finally {
                    try {
                        withContext(NonCancellable) {
                            try {
                                stage?.let { nativeStore.release(it) }
                            } finally {
                                withContext(Dispatchers.IO) { grant?.close() }
                            }
                        }
                    } finally {
                        operationBusy = false
                    }
                }
            }
        }
    }

    LaunchedEffect(nativeStore, needsNativeRestore) {
        if (!needsNativeRestore) return@LaunchedEffect
        var prepared: PreparedRegularPhoto? = null
        var preserveIndependentPro = false
        try {
            onNativeRestoreStage?.invoke("Store recovery started")
            val catalog = when (val restored = nativeStore.recover()) {
                is NativeWorkResult.Ok -> restored.value.also {
                    onNativeRestoreStage?.invoke("Store recovered")
                }
                is NativeWorkResult.Failed -> {
                    proDocument = ProDocument()
                    proSession = ProWorkspaceSession()
                    workspaceNavigation = WorkspaceNavigation()
                    nativeOpenError = nativeWorkMessage(restored.reason)
                    return@LaunchedEffect
                }
            }
            nativeCatalog = catalog
            val route = catalog.route
            val active = catalog.active
            val startupProOwner = coldExport?.takeIf { it.workspace == ExportWorkspace.PRO }
                ?.let { it.nativeOwnerId ?: it.id }
            val startupProRetired = startupProOwner != null && startupProOwner in catalog.retiredOwnerIds
            reconcileRetiredProExport(catalog.retiredOwnerIds)
            if (active == null) {
                if (route != null) {
                    proDocument = ProDocument()
                    proSession = ProWorkspaceSession()
                    closeCurrentPhoto(recoveryResolved = true)
                    workspaceNavigation = WorkspaceNavigation(current = route.workspace())
                } else if (startupProRetired) {
                    proDocument = ProDocument()
                    proSession = ProWorkspaceSession()
                    recoveredPhotoHandled = true
                    workspaceNavigation = WorkspaceNavigation()
                }
                return@LaunchedEffect
            }
            onNativeRestoreStage?.invoke("Active record load started")
            when (val loaded = nativeStore.load(active.ref)) {
                is NativeWorkResult.Failed -> {
                    proDocument = ProDocument()
                    proSession = ProWorkspaceSession()
                    workspaceNavigation = WorkspaceNavigation(current = (route ?: active.mode).workspace())
                    nativeOpenError = nativeWorkMessage(loaded.reason)
                }
                is NativeWorkResult.Ok -> {
                    val state = loaded.value.state
                    onNativeRestoreStage?.invoke("Active record loaded")
                    val standaloneRegular = isStandaloneRegular(state)
                    preserveIndependentPro = standaloneRegular && startupProOwner != null && !startupProRetired
                    val nativeRoute = (route ?: state.mode).workspace()
                    val keepExportRoute = standaloneRegular && (preserveIndependentPro ||
                        startupWorkspace == ExportWorkspace.COLLAGE || startupWorkspace == ExportWorkspace.GIF)
                    val ordinary = state.regular?.takeIf {
                        standaloneRegular && nativeRoute == WorkspaceMode.PHOTO &&
                            recoveredWorkspace == WorkspaceMode.PHOTO && !keepExportRoute &&
                            it.precision == null && it.ordinaryOriginalProof != null &&
                            !it.sourceId.startsWith(CATALOG_SOURCE_PREFIX) && it.uri.scheme == "content" &&
                            !it.uri.authority.isNullOrBlank() && it.uri.authority != context.packageName + ".nativework"
                    }
                    onNativeRestoreStage?.invoke("Photo preparation started")
                    prepared = try {
                        prepareNativePhoto(state, recoveredOwner = true, onPreparationStage = onNativeRestoreStage)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        if (ordinary == null || !ordinaryOriginalUnavailable(ordinary.uri, failure)) throw failure
                        workspaceNavigation = WorkspaceNavigation(current = nativeRoute)
                        activeOriginalRequest = RegularActiveOriginalRequest(active.ref, catalog.revision,
                            WorkspaceOperationToken(photoOwnerId, contentRevision))
                        return@LaunchedEffect
                    }
                    onNativeRestoreStage?.invoke("Photo prepared")
                    applyNativeWork(state, prepared, preserveIndependentPro)
                    onNativeRestoreStage?.invoke("Work installed")
                    prepared = null
                    nativeActive = loaded.value
                    workspaceNavigation = WorkspaceNavigation(current = if (keepExportRoute) recoveredWorkspace else nativeRoute)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            if (!preserveIndependentPro) {
                proDocument = ProDocument()
                proSession = ProWorkspaceSession()
            }
            nativeOpenError = "There is not enough memory to restore the previous editing session."
        } catch (_: Exception) {
            if (!preserveIndependentPro) {
                proDocument = ProDocument()
                proSession = ProWorkspaceSession()
            }
            nativeOpenError = "The previous editing session needs its source media before it can reopen."
        } finally {
            prepared?.discard()
            nativeReady = true
            onNativeRestoreStage?.invoke("Editor marked ready")
        }
    }

    fun canCheckpointNativeWork(): Boolean =
        nativeReady && switchRequest == null && !switchBusy && !busy && !exporting &&
            (standaloneRegularRoot() == null || gestureStart == null) && !liveGesture && !painting &&
            (workspaceNavigation.current != WorkspaceMode.PRO || proSession.isCheckpointReadyFor(proDocument))

    // An explicitly created canvas can start working recovery before any photo or named Open.
    fun canPublishFirstProCanvas(): Boolean =
        recoverStandaloneRegular && tileEntryBaseline == null && onDoneCollagePhoto == null &&
            recoveredPro == null && sourceUri == null && nativeActive == null &&
            (nativeCatalog?.let { catalog ->
                catalog.active == null && proSession.ownerId !in catalog.retiredOwnerIds &&
                    catalog.drafts.none { it.ref.id == proSession.ownerId }
            } ?: !needsNativeRestore) &&
            proSession.documentEstablished && ProMath.sizedBlankCanvas(proDocument)

    suspend fun checkpointNativeWork(
        current: NativeWorkState,
        expectedRootId: String?
    ): NativeWorkFailure? {
        val mode = current.mode
        val firstProCanvas = expectedRootId == null
        val checkpointProDocument = proDocument
        val checkpointProSession = proSession
        fun stillOwnsEdit(): Boolean = canCheckpointNativeWork() &&
            workspaceNavigation.current == mode.workspace() && nativeActive?.ref?.id == expectedRootId &&
            // An equal-recipe replacement cannot inherit the staged document's binding.
            (mode != NativeWorkMode.PRO || ownsProCapture(checkpointProDocument, checkpointProSession)) &&
            (!firstProCanvas || canPublishFirstProCanvas()) && captureNativeWork(mode) == current
        fun reportFailure(reason: NativeWorkFailure) {
            if (!stillOwnsEdit()) return
            if (firstProCanvas) nativeOpenError = nativeWorkMessage(reason)
            else notice = nativeWorkMessage(reason)
        }

        val prepared = when (val result = nativeStore.prepare(current)) {
            is NativeWorkResult.Ok -> result.value
            is NativeWorkResult.Failed -> {
                reportFailure(result.reason)
                return result.reason
            }
        }
        try {
            if (firstProCanvas || mode == NativeWorkMode.REGULAR && standaloneRegularRoot()?.ref?.id == current.id) {
                if (!firstProCanvas) {
                    StandaloneRegularCheckpointProbe.beforePublish?.let { beforePublish ->
                        currentCoroutineContext().ensureActive()
                        if (!stillOwnsEdit()) return NativeWorkFailure.STALE
                        beforePublish(requireNotNull(nativeActive).ref, prepared.state)
                        currentCoroutineContext().ensureActive()
                    }
                }
                val failed = commitStandaloneRoot(expectedRootId, ::stillOwnsEdit,
                    write = { catalog ->
                        if (firstProCanvas && catalog.drafts.any { it.ref.id == current.id }) {
                            NativeWorkResult.Failed(NativeWorkFailure.STALE)
                        } else nativeStore.acknowledge(catalog.revision, prepared)
                    },
                    onCommitted = { catalog ->
                        nativeActive = NativeWorkLoaded(requireNotNull(catalog.active).ref, prepared.state)
                    })
                if (failed != null) reportFailure(failed)
                return failed
            }
            // A prior checkpoint can advance this root while its new generation is staged.
            // Re-read on one stale revision while the exact completed edit still owns the route.
            repeat(2) {
                if (!stillOwnsEdit()) return NativeWorkFailure.STALE
                val catalog = when (val loaded = nativeStore.recover()) {
                    is NativeWorkResult.Ok -> loaded.value
                    is NativeWorkResult.Failed -> {
                        notice = nativeWorkMessage(loaded.reason)
                        return loaded.reason
                    }
                }
                if (catalog.active?.ref?.id != current.id || !stillOwnsEdit()) return NativeWorkFailure.STALE
                suspend fun acknowledgeEdit(): NativeWorkResult<NativeWorkCatalog> {
                    val result = nativeStore.acknowledge(catalog.revision, prepared,
                        onVerifiedCatalog = if (mode == NativeWorkMode.PRO) onVerifiedProCheckpoint else null)
                    if (result is NativeWorkResult.Ok) {
                        nativeCatalog = result.value
                        nativeActive = result.value.active?.let { NativeWorkLoaded(it.ref, prepared.state) }
                    }
                    return result
                }
                // A canceled view effect can still commit on disk. Deliver that result to this host
                // before its successor compares the next view with the acknowledged state.
                val outcome = if (mode == NativeWorkMode.PRO) standaloneRegularWriter.withLock {
                    currentCoroutineContext().ensureActive()
                    if (!stillOwnsEdit()) return NativeWorkFailure.STALE
                    withContext(NonCancellable) { acknowledgeEdit() }
                } else acknowledgeEdit()
                when (val result = outcome) {
                    is NativeWorkResult.Ok -> return null
                    is NativeWorkResult.Failed -> if (result.reason != NativeWorkFailure.STALE) {
                        if (stillOwnsEdit()) notice = nativeWorkMessage(result.reason)
                        return result.reason
                    }
                }
            }
            if (stillOwnsEdit()) notice = nativeWorkMessage(NativeWorkFailure.STALE)
            return NativeWorkFailure.STALE
        } finally {
            withContext(NonCancellable) { nativeStore.release(prepared) }
        }
    }

    val viewportCandidate = if (workspaceNavigation.current == WorkspaceMode.PHOTO &&
        standaloneRegularRoot() != null && pendingRestoredViewport == null &&
        canvasViewportSize != IntSize.Zero && canCheckpointNativeWork()) currentRegularViewport() else null
    val viewportOwner = photoOwnerId
    val ordinalRevision = contentRevision.takeIf { viewportCandidate?.selectedObjectIndex != null }
    LaunchedEffect(viewportOwner, viewportCandidate, ordinalRevision) {
        val view = viewportCandidate ?: return@LaunchedEffect
        val desired = view.takeUnless {
            it.tool == EditTab.LOOKS.name && it.zoom == 1f && it.precisionControl == null
        }
            ?.let { RegularViewportCheckpoint(it, ordinalRevision) }
        if (settledRegularViewport != desired) {
            // Let the viewport settle without delaying changes to the edit document.
            delay(200)
            if (photoOwnerId == viewportOwner && workspaceNavigation.current == WorkspaceMode.PHOTO &&
                standaloneRegularRoot(viewportOwner) != null && canCheckpointNativeWork() &&
                pendingRestoredViewport == null && currentRegularViewport() == view &&
                (ordinalRevision == null || ordinalRevision == contentRevision)) {
                settledRegularViewport = desired
            }
        }
    }

    val waitingProSave = proWorkingSaveReceipt
    val proCheckpointSession = proSession.takeIf { workspaceNavigation.current == WorkspaceMode.PRO }
    val proCheckpointView = proCheckpointSession?.let { session ->
        // Keep the exact Save receipt's view as the effect key until the receipt completes.
        if (waitingProSave != null) waitingProSave.expected.pro?.settledContext
        else settledProView(session, proDocument)
    }
    LaunchedEffect(nativeActive?.ref?.id, workspaceNavigation.current, contentRevision,
        proSession.contentRevision, proSession.selectedLayer, activePhotoProject,
        // The readiness key also wakes this effect when the matching child session arrives.
        proSession.saveTarget.savedRef, canCheckpointNativeWork(), waitingProSave, settledRegularViewport,
        proCheckpointSession?.ownerId, proCheckpointSession?.saveTarget?.workId,
        proCheckpointSession?.sourceRevision, proCheckpointSession?.checkpointBinding, proCheckpointView) {
        var failure: NativeWorkFailure? = NativeWorkFailure.STALE
        try {
            if (!canCheckpointNativeWork()) return@LaunchedEffect
            val mode = when (workspaceNavigation.current) {
                WorkspaceMode.PHOTO -> NativeWorkMode.REGULAR
                WorkspaceMode.PRO -> NativeWorkMode.PRO
                else -> return@LaunchedEffect
            }
            val previous = if (mode == NativeWorkMode.PRO) {
                standaloneRegularWriter.withLock { nativeActive }
            } else nativeActive
            if (!canCheckpointNativeWork() || workspaceNavigation.current != mode.workspace()) return@LaunchedEffect
            if (previous == null && (mode != NativeWorkMode.PRO || !canPublishFirstProCanvas())) return@LaunchedEffect
            val current = captureNativeWork(mode)
            if (previous != null && current.id != previous.ref.id) return@LaunchedEffect
            if (waitingProSave != null && waitingProSave.expected != current) {
                waitingProSave.result.complete(NativeWorkFailure.STALE)
            }
            failure = if (previous?.state == current) null else checkpointNativeWork(current, previous?.ref?.id)
        } finally {
            if (waitingProSave != null && proWorkingSaveReceipt === waitingProSave &&
                currentCoroutineContext().isActive) {
                val exact = failure == null && canCheckpointNativeWork() &&
                    workspaceNavigation.current == WorkspaceMode.PRO &&
                    nativeActive?.state == waitingProSave.expected &&
                    captureNativeWork(NativeWorkMode.PRO) == waitingProSave.expected
                waitingProSave.result.complete(if (exact) null else failure ?: NativeWorkFailure.STALE)
            }
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val cancelCurrentDraft by rememberUpdatedState({ cancelDraft() })
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) cancelCurrentDraft()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            cancelCurrentDraft()
        }
    }

    catalogPickerRequest?.let { request ->
        key(request.id) {
            fun consumePicker(): Boolean {
                if (catalogPickerRequest !== request) return false
                catalogPickerRequest = null
                return showCatalog && workspaceNavigation.current == WorkspaceMode.PHOTO && pendingDeparture == null
            }
            val cameraSet = request.pick == CatalogPick.MULTIPLE_CAMERA_RAW
            if (request.pick == CatalogPick.MULTIPLE_PHOTOS || cameraSet) {
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                    if (consumePicker()) {
                        importRegularCatalogPhotos(uris, if (cameraSet) CatalogPick.CAMERA_RAW else CatalogPick.PHOTO)
                    }
                }
                LaunchedEffect(request.id) {
                    picker.launch(if (cameraSet) regularCameraRawPickerMimeTypes() else regularCatalogPhotoMimeTypes())
                }
            } else {
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (consumePicker() && uri != null) addRegularCatalogPhoto(uri, pick = request.pick)
                }
                LaunchedEffect(request.id) {
                    picker.launch(when (request.pick) {
                        CatalogPick.DNG -> regularDngPickerMimeTypes()
                        CatalogPick.CAMERA_RAW -> regularCameraRawPickerMimeTypes()
                        else -> regularCatalogPhotoMimeTypes()
                    })
                }
            }
        }
    }

    LaunchedEffect(precisionSourceProfileChoice, pendingDeparture, photoOwnerId, contentRevision,
        workspaceNavigation.current) {
        val choice = precisionSourceProfileChoice ?: return@LaunchedEffect
        if (!ownsPrecisionSourceProfileChoice(choice)) {
            precisionSourceProfileChoice = null
            if (pendingDeparture?.token == choice.token) cancelDeparture()
        }
    }

    photoPickerToken?.let { launchToken ->
        key(launchToken.operationId) {
            val kind = pendingDeparture?.takeIf { it.token == launchToken }?.kind
            fun accept(uri: Uri?) {
                val pending = pendingDeparture ?: return
                if (photoPickerToken != launchToken || pending.token != launchToken ||
                    pending.kind != kind || !departureOwned(pending)) return
                val format = when (pending.kind) {
                    PhotoDepartureKind.PICK_PHOTO -> null
                    PhotoDepartureKind.PICK_PRECISION -> RegularPrecisionFormat.PNG16
                    PhotoDepartureKind.PICK_HDR_PQ -> RegularPrecisionFormat.REC2020_PQ_PNG16
                    PhotoDepartureKind.PICK_DNG -> RegularPrecisionFormat.DNG
                    PhotoDepartureKind.PICK_NEF -> RegularPrecisionFormat.NIKON_D1H_NEF
                    PhotoDepartureKind.PICK_NIKON_D2H -> RegularPrecisionFormat.NIKON_D2H_NEF
                    PhotoDepartureKind.PICK_CANON_350D -> RegularPrecisionFormat.CANON_350D_CR2
                    PhotoDepartureKind.PICK_CANON_400D -> RegularPrecisionFormat.CANON_400D_CR2
                    PhotoDepartureKind.PICK_CANON_450D -> RegularPrecisionFormat.CANON_450D_CR2
                    PhotoDepartureKind.PICK_CANON_40D -> RegularPrecisionFormat.CANON_40D_CR2
                    PhotoDepartureKind.PICK_CANON_30D -> RegularPrecisionFormat.CANON_30D_CR2
                    PhotoDepartureKind.PICK_CANON_1000D -> RegularPrecisionFormat.CANON_1000D_CR2
                    PhotoDepartureKind.PICK_CANON_500D -> RegularPrecisionFormat.CANON_500D_CR2
                    PhotoDepartureKind.PICK_CANON_20D -> RegularPrecisionFormat.CANON_20D_CR2
                    PhotoDepartureKind.PICK_SONY_A7S_III -> RegularPrecisionFormat.SONY_A7S_III_ARW
                    PhotoDepartureKind.PICK_TIFF -> RegularPrecisionFormat.TIFF16
                    else -> return
                }
                photoPickerToken = null
                if (uri == null) cancelDeparture()
                else openPreparedPhoto(PhotoReplacement(uri, precisionFormat = format))
            }
            if (kind == PhotoDepartureKind.PICK_DNG || kind == PhotoDepartureKind.PICK_TIFF ||
                kind == PhotoDepartureKind.PICK_HDR_PQ ||
                kind == PhotoDepartureKind.PICK_NEF || kind == PhotoDepartureKind.PICK_NIKON_D2H ||
                kind == PhotoDepartureKind.PICK_CANON_350D || kind == PhotoDepartureKind.PICK_CANON_400D ||
                kind == PhotoDepartureKind.PICK_CANON_450D || kind == PhotoDepartureKind.PICK_CANON_40D ||
                kind == PhotoDepartureKind.PICK_CANON_30D || kind == PhotoDepartureKind.PICK_CANON_1000D ||
                kind == PhotoDepartureKind.PICK_CANON_20D || kind == PhotoDepartureKind.PICK_CANON_500D ||
                kind == PhotoDepartureKind.PICK_SONY_A7S_III) {
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), ::accept)
                LaunchedEffect(launchToken.operationId) {
                    val mimeTypes = when (kind) {
                        PhotoDepartureKind.PICK_HDR_PQ -> arrayOf("image/png")
                        PhotoDepartureKind.PICK_DNG -> regularDngPickerMimeTypes()
                        PhotoDepartureKind.PICK_NEF, PhotoDepartureKind.PICK_NIKON_D2H ->
                            arrayOf("image/x-nikon-nef", "image/nef", "application/octet-stream")
                        PhotoDepartureKind.PICK_CANON_350D, PhotoDepartureKind.PICK_CANON_400D,
                        PhotoDepartureKind.PICK_CANON_450D, PhotoDepartureKind.PICK_CANON_40D,
                        PhotoDepartureKind.PICK_CANON_30D, PhotoDepartureKind.PICK_CANON_1000D,
                        PhotoDepartureKind.PICK_CANON_20D, PhotoDepartureKind.PICK_CANON_500D ->
                            arrayOf("image/x-canon-cr2", "image/cr2", "application/octet-stream")
                        PhotoDepartureKind.PICK_SONY_A7S_III ->
                            arrayOf("image/x-sony-arw", "image/arw", "application/octet-stream")
                        else -> arrayOf("image/tiff", "image/x-tiff", "application/octet-stream")
                    }
                    picker.launch(mimeTypes)
                }
            } else {
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(), ::accept)
                LaunchedEffect(launchToken.operationId) {
                    picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
            }
        }
    }

    LaunchedEffect(initialCollagePhoto?.uri, restoredCollageChild?.editorOwner) {
        val photo = initialCollagePhoto ?: return@LaunchedEffect
        val child = restoredCollageChild
        if (child == null) {
            loadPhoto(Uri.parse(photo.uri), photo.edits, establishBaseline = true,
                expectedCollageSource = photo.sourceIdentity)
        } else {
            loadPhoto(Uri.parse(child.uri), child.edits, establishBaseline = true,
                projectRef = child.saved, restoredOwnerId = child.editorOwner,
                expectedCollageSource = child.source, onLoaded = {
                    contentRevision = child.revision
                    photoEntryDocument = photo.edits
                    baselineDocument = child.clean
                    history = child.history
                    selectedTab = EditTab.entries.firstOrNull { it.name == child.tool } ?: EditTab.LOOKS
                    activeLook = child.activeLook
                    selectedPrivacy = child.selectedPrivacy
                    creativeTools = child.creative
                    dockMixerTarget = child.mixerTarget.takeIf { selectedTab == EditTab.MIXER }
                    dockDevelopTarget = child.developTarget?.takeIf { it.tab == selectedTab }
                    dockFrameControl = child.frameControl
                    dockCropAdjustment = child.cropAdjustment
                    chromeVisible = child.chromeVisible
                    zoom = child.zoom
                    panX = child.panX
                    panY = child.panY
                    notice = "Tile draft resumed"
                })
        }
    }

    BackHandler(enabled = onDoneCollagePhoto != null) {
        requestTileBack()
    }
    BackHandler(
        enabled = onDoneCollagePhoto == null &&
            workspaceNavigation.current == WorkspaceMode.PHOTO &&
            (workspaceNavigation.previewBack() != null || original != null || busy || exporting)
    ) {
        if (busy || exporting) {
            val pending = photoExport.pending
            if (exporting && photoExport.copyingOrdinaryPng && !chromeVisible && original != null &&
                precisionSource == null && nativeActive?.state?.link == null && pending != null &&
                (pending.nativeOwnerId ?: pending.id) == photoOwnerId
            ) {
                chromeVisible = true
            }
            notice = if (exporting) "Finish the export before leaving this photo."
                else "Wait for the current photo operation to finish."
        } else {
            if (cancelDraft()) Unit
            else if (!chromeVisible) chromeVisible = true
            else requestRegularBack()
        }
    }

    val editingBlurBrush = selectedTab == EditTab.PRIVACY &&
        document.privacy.getOrNull(selectedPrivacy)?.kind == PrivacyKind.BLUR_BRUSH
    val cropTab = selectedTab == EditTab.CROP
    val previewEdits = if (cropTab) {
        // Canonicalize even ORIGINAL -> ORIGINAL before the first pointer move.
        // moveCrop will retain exactly these anchors, so dragging a fresh cover's
        // crop never invalidates the uncropped preview or disposes its overlay.
        // This temporary recipe does not dirty the document or add history.
        val authoringGeometry = PhotoGeometry.from(document)
        document.copy(
            privacy = document.privacy.map { mark ->
                if (mark.authoringGeometry == null) mark.copy(authoringGeometry = authoringGeometry) else mark
            },
            crop = CropRatio.ORIGINAL, cropFrame = null, cropCenterX = .5f,
            cropCenterY = .5f, cropFrameRatioLocked = false
        )
    } else document
    val loadedPrecision = precisionSource
    val previewOriginal = original
    val hdrPreviewSupported = regularHdrPreviewAvailable()
    val previewHostActive = previewOriginal != null && nativeReady &&
        workspaceNavigation.current == WorkspaceMode.PHOTO && !showCatalog
    val previewColor = useRegularPreviewColorWindow(
        wideRequested = widePreviewRequested && loadedPrecision != null && previewHostActive,
        hdrRequested = hdrPreviewSupported && hdrPreviewRequested &&
            loadedPrecision is RegularHdrLinearSource && outputProof == null && previewHostActive
    )
    val hdrPreviewActive = previewColor == RegularPreviewColor.HDR
    val widePreviewActive = previewColor == RegularPreviewColor.DISPLAY_P3
    val wideBefore = widePreviewActive && compare
    val precisionPreviewDocument = if (compare) {
        EditDocument(
            precisionPerspective = document.precisionPerspective,
            precisionLens = document.precisionLens.copy(edgeLight = 0f, useVignetteWithCalibration = false)
        )
    } else document
    val precisionPreviewProof = if (compare) null else outputProof
    val expectedPrecisionPreview = previewOriginal?.let {
        PreviewStamp(it, precisionPreviewDocument, precisionPreviewProof, wideGamut = widePreviewActive,
            hdr = hdrPreviewActive)
    }
    val precisionBeforeImage = previewState.precisionBefore
        ?.takeIf { it.first == expectedPrecisionPreview }?.second
    val widePreviewReady = widePreviewActive && if (wideBefore) precisionBeforeImage != null
        else previewState.processedStamp == expectedPrecisionPreview
    val hdrPreviewReady = hdrPreviewActive && if (compare) precisionBeforeImage != null
        else previewState.processedStamp == expectedPrecisionPreview
    if (loadedPrecision != null && previewOriginal != null) {
        RenderRegularPrecisionPreview(previewState, previewOriginal, loadedPrecision, precisionPreviewDocument,
            precisionPreviewProof, wideGamut = widePreviewActive, hdr = hdrPreviewActive, before = compare,
            onWidePreviewFailure = { widePreviewRequested = false },
            onHdrPreviewFailure = { hdrPreviewRequested = false }) { message ->
            if (compare && !widePreviewActive) compare = false
            notice = message
        }
    } else {
        RenderRegularPhotoPreview(
            state = previewState,
            original = original,
            previewEdits = previewEdits,
            cropTab = cropTab,
            liveGesture = liveGesture,
            painting = painting,
            renderWhilePainting = editingBlurBrush || inkMove != null,
            currentDocument = { document },
            onError = { notice = it }
        )
    }

    val displayedNotice = notice
    val displayedExportNoticeVersion = exportNoticeVersion
    LaunchedEffect(displayedNotice, displayedExportNoticeVersion) {
        if (displayedNotice.isNotEmpty()) {
            delay(4500L)
            if (notice == displayedNotice && exportNoticeVersion == displayedExportNoticeVersion) notice = ""
        }
    }

    if (!nativeReady) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Restoring work…", color = EditorWhite)
        }
        return
    }

    switchRequest?.takeIf { it.hasWork || switchError != null }?.let { request ->
        val proDocument = request.source.pro?.document.takeIf { request.source.mode == NativeWorkMode.PRO }
        val proUnavailable = if (request.source.mode == NativeWorkMode.PRO && proDocument?.layers.isNullOrEmpty())
            "An empty Pro canvas cannot be saved or brought to Regular." else null
        val bringUnavailable = when {
            !request.hasWork -> "No working media to bring."
            proUnavailable != null -> proUnavailable
            proDocument != null && ProPrecisionBridge.isLayeredPrecision(proDocument) &&
                proDocument.layerTree?.groupEffectStacks?.isNotEmpty() == true ->
                "Bring to Regular is unavailable for layered 16-bit projects with group effects. You can keep editing in Pro."
            else -> regularBringUnavailable(request.source)
        }
        WorkspaceTransferDialog(
            state = WorkspaceTransferPresentation(
                destination = request.destination.workspace(),
                saveUnavailable = if (request.hasWork) proUnavailable else "No working media to save.",
                bringUnavailable = bringUnavailable,
                name = switchName, collisionName = switchCollision?.name, error = switchError,
                working = switchBusy, cancelEnabled = !switchCommitting
            ),
            onDiscard = { launchNativeSwitch(request, bring = false) },
            onSave = {
                val named = if (request.source.mode == NativeWorkMode.REGULAR)
                    activePhotoProject else proSession.saveTarget.savedRef
                val name = switchName
                if (named != null) launchNativeSwitch(request, bring = false, save = ProjectSaveIntent.Update(named))
                else if (name == null) switchName = ""
                else if (name.isBlank()) switchError = "Enter a project name."
                else {
                    switchCollision = null
                    launchNativeSwitch(request, bring = false, save = ProjectSaveIntent.Create(name))
                }
            },
            onBring = { launchNativeSwitch(request, bring = true) },
            onCancel = { if (!switchCommitting) clearSwitchRequest() },
            onNameChange = { switchName = it; switchCollision = null; switchError = null },
            onReplace = { switchCollision?.let {
                launchNativeSwitch(request, bring = false, save = ProjectSaveIntent.Replace(it))
            } }
        )
    }

    photoPackageChoice?.takeIf {
        it.ownerId == photoOwnerId && it.contentRevision == contentRevision &&
            workspaceNavigation.current == WorkspaceMode.PHOTO
    }?.let { target ->
        fun ownsChoice() = photoPackageChoice == target && target.ownerId == photoOwnerId &&
            target.contentRevision == contentRevision && workspaceNavigation.current == WorkspaceMode.PHOTO
        RegularPhotoPackageChoices(
            canSave = sourceUri != null && original != null,
            onOpen = {
                if (ownsChoice()) {
                    photoPackageChoice = null
                    startPhotoPackage(RegularPhotoPackageAction.Open)
                }
            },
            onSave = { withOriginal ->
                if (ownsChoice()) {
                    photoPackageChoice = null
                    savePhotoPackage(withOriginal)
                }
            },
            onDismiss = { if (photoPackageChoice == target) photoPackageChoice = null }
        )
    }
    LaunchedEffect(photoPackageTransfer, photoOwnerId, contentRevision, workspaceNavigation.current) {
        val active = photoPackageTransfer
        if (active != null && (active.token.ownerId != photoOwnerId ||
                active.token.contentRevision != contentRevision || workspaceNavigation.current != WorkspaceMode.PHOTO)) {
            photoPackageTransfer = null
        }
    }
    photoPackageTransfer?.let { transfer ->
        key(transfer.token.operationId) {
            fun ownsPackage() = photoPackageTransfer === transfer && transfer.token.ownerId == photoOwnerId &&
                transfer.token.contentRevision == contentRevision && workspaceNavigation.current == WorkspaceMode.PHOTO
            RegularPhotoPackageFlow(context, transfer.action, ::ownsPackage, onOpen = { prepared ->
                if (!ownsPackage()) false
                else {
                    photoPackageTransfer = null
                    requestPhotoReplacement(PhotoReplacement(prepared.uri, edits = prepared.recipe.document,
                        precisionFormat = prepared.recipe.precisionFormat, packagedPhoto = prepared))
                    pendingDeparture?.replacement?.packagedPhoto === prepared
                }
            }, onFinish = { message ->
                if (ownsPackage()) {
                    photoPackageTransfer = null
                    if (message != null) notice = message
                }
            })
        }
    }

    val activeOriginal = activeOriginalRequest
    val draftOriginal = draftOriginalRequest
    val namedOriginal = namedOriginalRequest
    val catalogOriginal = catalogNamedOriginal
    if (catalogOriginal != null) {
        fun dismissCatalogOriginal() {
            if (!busy && catalogNamedOriginal === catalogOriginal) {
                if (pendingDeparture == catalogOriginal.departure && departureOwned(catalogOriginal.departure)) {
                    cancelDeparture()
                } else clearNamedOriginal()
            }
        }
        AlertDialog(
            onDismissRequest = ::dismissCatalogOriginal,
            title = { Text("Saved project needs its original photo") },
            text = { Text(nativeOpenError ?: "Catalog has a verified location for this project's original.") },
            confirmButton = {
                TextButton(enabled = !busy && ownsCatalogNamedOriginal(catalogOriginal),
                    onClick = { openCatalogNamedOriginal(catalogOriginal) }) {
                    Text("Use verified Catalog original")
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = ::dismissCatalogOriginal) { Text("Cancel") }
            }
        )
    } else if (namedOriginal != null) {
        RegularExactOriginalDialog(
            request = namedOriginal, pickerAttempt = namedOriginalPicker, busy = busy,
            title = "Saved project needs its original photo", mimeTypes = arrayOf("image/*", "application/octet-stream"),
            message = nativeOpenError ?: "Choose the original file used by this saved project.",
            ownsRequest = { ownsNamedOriginal(namedOriginal) },
            onChoose = {
                if (ownsNamedOriginal(namedOriginal) && !busy && namedOriginalPicker == null) {
                    namedOriginalPicker = Any()
                }
            },
            onResult = { attempt, uri ->
                if (namedOriginalPicker === attempt && ownsNamedOriginal(namedOriginal)) {
                    namedOriginalPicker = null
                    if (uri != null && !busy) {
                        val alternate = uri.normalizeScheme()
                        if (alternate.scheme == "content" && !alternate.authority.isNullOrBlank()) {
                            nativeOpenError = null
                            openPreparedPhoto(namedOriginal.replacement.copy(uri = alternate), namedOriginal)
                        } else nativeOpenError = "The file could not be verified as the exact original. Your photo is unchanged."
                    }
                }
            },
            onDismiss = {
                if (!busy && namedOriginalRequest === namedOriginal) {
                    if (pendingDeparture == namedOriginal.departure && departureOwned(namedOriginal.departure)) {
                        cancelDeparture()
                    } else clearNamedOriginal()
                }
            }
        )
    } else if (draftOriginal != null) {
        RegularExactOriginalDialog(
            request = draftOriginal, pickerAttempt = draftOriginalPicker, busy = busy,
            title = "Working draft needs its original",
            mimeTypes = when (draftOriginal.format) {
                null -> arrayOf("image/*", "application/octet-stream")
                RegularPrecisionFormat.TIFF16 -> arrayOf("image/tiff", "image/x-tiff", "application/octet-stream")
                else -> arrayOf("image/png", "application/octet-stream")
            },
            message = nativeOpenError ?: "Choose the original file used by this working draft.",
            ownsRequest = { ownsDraftOriginal(draftOriginal) },
            onChoose = {
                if (ownsDraftOriginal(draftOriginal) && !busy && draftOriginalPicker == null) {
                    draftOriginalPicker = Any()
                }
            },
            onResult = { attempt, uri ->
                if (draftOriginalPicker === attempt && ownsDraftOriginal(draftOriginal)) {
                    draftOriginalPicker = null
                    if (uri != null && !busy) {
                        nativeOpenError = null
                        openWorkingDraft(draftOriginal.ref.id, NativeWorkMode.REGULAR, draftOriginal.departure, uri)
                    }
                }
            },
            onDismiss = { if (!busy) dismissDraftOriginal(draftOriginal) }
        )
    } else if (activeOriginal != null) {
        RegularExactOriginalDialog(
            request = activeOriginal, pickerAttempt = activeOriginalPicker, busy = busy,
            title = "Working photo needs its original",
            mimeTypes = arrayOf("image/*", "application/octet-stream"),
            message = activeOriginalStatus.message,
            ownsRequest = { ownsActiveOriginal(activeOriginal) },
            canChoose = activeOriginalStatus != RegularActiveOriginalStatus.STALE,
            beforeLaunch = { attempt ->
                val allowed = !busy && activeOriginalPicker === attempt &&
                    checkActiveOriginalCatalog(activeOriginal) && !busy && activeOriginalPicker === attempt
                if (!allowed && activeOriginalPicker === attempt) activeOriginalPicker = null
                allowed
            },
            onChoose = {
                if (ownsActiveOriginal(activeOriginal) && !busy && activeOriginalPicker == null &&
                    activeOriginalStatus != RegularActiveOriginalStatus.STALE) {
                    activeOriginalStatus = RegularActiveOriginalStatus.CHOOSE
                    activeOriginalPicker = Any()
                }
            },
            onResult = { attempt, uri ->
                if (activeOriginalPicker === attempt && ownsActiveOriginal(activeOriginal)) {
                    activeOriginalPicker = null
                    if (uri != null) restoreActiveOriginal(activeOriginal, uri)
                }
            },
            onDismiss = {
                if (!busy && activeOriginalRequest === activeOriginal) {
                    activeOriginalRequest = null
                    activeOriginalPicker = null
                }
            }
        )
    } else nativeOpenError?.let { message ->
        AlertDialog(onDismissRequest = { nativeOpenError = null },
            title = { Text("Could not open the work") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { nativeOpenError = null }) { Text("OK") } })
    }

    if (workspaceNavigation.current == WorkspaceMode.PRO) {
        val mountedOwner = proSession.ownerId
        val mountedGeneration = proMountGeneration
        key(mountedOwner, mountedGeneration) {
            val observer = LocalRegularEmptyProBackReadiness.current
            val observedMount = if (observer == null) null else {
                val host = LocalView.current
                val mount = remember(observer, host) { RegularEmptyProBackMount(host) }
                DisposableEffect(mount) {
                    onDispose {
                        mount.active = false
                        observer(mount, null)
                    }
                }
                mount
            }
            ProWorkspaceScreenContent(
                document = proDocument,
                onDocument = { proDocument = it },
                onBack = ::leaveWorkspace,
                onSwitch = ::chooseWorkspace,
                session = proSession,
                onSession = { snapshot ->
                    proSession = snapshot
                    if (observer != null && observedMount != null) {
                        val appliedDocument = proDocument
                        val appliedBinding = snapshot.checkpointBinding
                        val empty = appliedDocument == ProDocument() && !snapshot.documentEstablished
                        fun stillCurrent(): Boolean {
                            val current = proSession
                            return empty && observedMount.active && observedMount.host.isAttachedToWindow &&
                                workspaceNavigation.current == WorkspaceMode.PRO &&
                                proMountGeneration == mountedGeneration && proDocument === appliedDocument &&
                                current.ownerId == mountedOwner && !current.documentEstablished &&
                                current.checkpointBinding == appliedBinding &&
                                appliedBinding?.matches(appliedDocument, current) == true
                        }
                        observer(observedMount, if (stillCurrent()) {
                            RegularEmptyProBackReady(
                                observedMount, observedMount.host, mountedGeneration, ::stillCurrent
                            )
                        } else null)
                    }
                },
                onRequestRegularTransfer = { captured, session ->
                    if (ownsProCapture(captured, session)) {
                        proSession = session
                        requestNativeSwitch(NativeWorkMode.REGULAR)
                    } else nativeOpenError = nativeWorkMessage(NativeWorkFailure.STALE)
                },
                onRevokeWorkingSession = ::revokeWorkingOwner,
                saveCapturedProject = ::saveCapturedPro,
                inlineSaveAcknowledgement = inlineProSaveAcknowledgement,
                onInlineSaveAcknowledged = { consumed ->
                    if (inlineProSaveAcknowledgement === consumed) inlineProSaveAcknowledgement = null
                },
                linkedPortableLineage = nativeActive?.state?.let { active ->
                    active.pro?.nativeOwnerKey() == proSession.nativeOwnerKey() && active.regular != null
                } == true,
                linkedDraftDirty = nativeActive?.state?.let { active ->
                    active.pro?.nativeOwnerKey() == proSession.nativeOwnerKey() &&
                        active.regular?.ownerId == photoOwnerId &&
                        (document != baselineDocument || sourceUri?.toString() != baselineUri)
                } == true,
                workingDrafts = workingDrafts(NativeWorkMode.PRO),
                onOpenWorkingDraft = { id, captured, session ->
                    if (ownsProCapture(captured, session)) {
                        proSession = session
                        openWorkingDraft(id, NativeWorkMode.PRO)
                    } else nativeOpenError = nativeWorkMessage(NativeWorkFailure.STALE)
                },
                relinkTypedOriginal = relink@{ layer, alias, ownsRequest ->
                    val outgoing = nativeActive ?: return@relink NativeWorkFailure.UNAVAILABLE
                    val captured = captureNativeWork(NativeWorkMode.PRO)
                    fun stillOwned() = ownsRequest() && workspaceNavigation.current == WorkspaceMode.PRO &&
                        nativeActive?.ref == outgoing.ref && ownsProSource(captured) &&
                        captureNativeWork(NativeWorkMode.PRO) == captured

                    if (busy || switchBusy || switchRequest != null || !stillOwned())
                        return@relink NativeWorkFailure.STALE
                    val reference = layer.precisionPng16 ?: return@relink NativeWorkFailure.INVALID
                    val link = captured.link
                    operationBusy = true
                    var prepared: NativeWorkPrepared? = null
                    var photo: PreparedRegularPhoto? = null
                    var rebound: NativeDerivativeRef? = null
                    try {
                        withContext(Dispatchers.IO) {
                            val job = currentCoroutineContext()
                            try {
                                resolver.takePersistableUriPermission(alias, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            } catch (_: SecurityException) {}
                            if (link?.isLayeredPrecision != true || alias.toString() == layer.uri) {
                                ProPrecisionBridge.open(resolver, alias, ProPrecisionBridge.typedIdentity(reference),
                                    reference.inputProfile, reference.sourceFormat) { job.ensureActive() }
                            }
                        }
                        if (!stillOwned()) return@relink NativeWorkFailure.STALE
                        var relinked = captured.relinkTypedOriginal(layer, alias)
                        if (relinked == captured) return@relink null
                        val derivative = link?.takeIf {
                            it.isLayeredPrecision || it.ownedPlacementId == layer.nativePlacementId
                        }?.derivative
                        if (derivative != null) {
                            val result = if (link?.isLayeredPrecision == true) {
                                nativeStore.stageLayeredRelinkedDerivative(derivative, layer, alias)
                            } else {
                                nativeStore.stageRelinkedDerivative(
                                    derivative, layer, alias, requireNotNull(link?.precisionProfile)
                                )
                            }
                            val replacement = when (result) {
                                is NativeWorkResult.Ok -> result.value
                                is NativeWorkResult.Failed -> return@relink result.reason
                            }
                            if (replacement !== derivative) {
                                rebound = replacement
                                relinked = relinked.copy(link = requireNotNull(link).copy(derivative = replacement))
                            }
                        }
                        if (!stillOwned()) return@relink NativeWorkFailure.STALE
                        if (relinked.regular?.uri != captured.regular?.uri) photo = prepareNativePhoto(relinked)
                        val work = when (val result = nativeStore.prepare(relinked)) {
                            is NativeWorkResult.Ok -> result.value
                            is NativeWorkResult.Failed -> return@relink result.reason
                        }
                        prepared = work
                        beforeNativeOpenPublication()
                        commitStandaloneRoot(outgoing.ref.id, ::stillOwned,
                            write = { catalog ->
                                if (catalog.active?.ref != outgoing.ref) {
                                    NativeWorkResult.Failed(NativeWorkFailure.STALE)
                                } else nativeStore.acknowledge(catalog.revision, work, route = NativeWorkMode.PRO)
                            },
                            onCommitted = { catalog ->
                                nativeActive = NativeWorkLoaded(requireNotNull(catalog.active).ref, work.state)
                                applyNativeWork(work.stateForInstall(), photo, initialProNotice = "Original relinked. Layer edits preserved.")
                                photo = null
                                proMountGeneration++
                            })
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: OutOfMemoryError) {
                        NativeWorkFailure.LIMIT
                    } catch (_: Exception) {
                        NativeWorkFailure.UNAVAILABLE
                    } finally {
                        photo?.discard()
                        withContext(NonCancellable) {
                            prepared?.let { nativeStore.release(it) }
                            rebound?.let { nativeStore.release(it) }
                        }
                        operationBusy = false
                    }
                },
                typedRelinkAvailable = nativeActive?.state?.let { active ->
                    active.pro?.nativeOwnerKey() == proSession.nativeOwnerKey()
                } == true,
                openStandaloneNamedProject = open@{ named, source, ownsRequest ->
                    val outgoing = nativeActive
                    val previousPro = source.session
                    val previousPhotoOwner = photoOwnerId
                    val previousPhotoRevision = contentRevision
                    fun stillOwned() = ownsRequest() && workspaceNavigation.current == WorkspaceMode.PRO &&
                        proSession.ownerId == previousPro.ownerId && proSession.saveTarget == previousPro.saveTarget &&
                        proSession.contentRevision == previousPro.contentRevision &&
                        proSession.sourceRevision == previousPro.sourceRevision && ownsProCapture(source.document, previousPro) &&
                        photoOwnerId == previousPhotoOwner && contentRevision == previousPhotoRevision

                    if (busy || switchBusy || switchRequest != null || !stillOwned()) {
                        return@open NativeWorkFailure.STALE
                    }
                    operationBusy = true
                    try {
                        stageStandaloneProNamedOpen(nativeStore, named, source, outgoing) { work, parked, claim ->
                            beforeNativeOpenPublication()
                            commitStandaloneRoot(outgoing?.ref?.id, ::stillOwned,
                                write = { catalog ->
                                    if (catalog.active?.ref != outgoing?.ref) {
                                        NativeWorkResult.Failed(NativeWorkFailure.STALE)
                                    } else {
                                        val published = nativeStore.acknowledge(
                                            catalog.revision, work, displaced = parked, openedPro = claim
                                        )
                                        if (published is NativeWorkResult.Ok) {
                                            claim.discardedOwnerId?.let { reconcileRetiredProExport(setOf(it)) }
                                        }
                                        published
                                    }
                                },
                                onCommitted = { catalog ->
                                    nativeActive = NativeWorkLoaded(requireNotNull(catalog.active).ref, work.state)
                                    applyNativeProWork(work.stateForInstall().pro, initialNotice = "Pro project opened")
                                })
                        }
                    } finally {
                        operationBusy = false
                    }
                },
                prepareOpenedNamedProject = prepareOpenedNamedProject@{ loaded ->
                    stagedNamedPro?.photo?.discard()
                    stagedNamedPro = null
                    val manifest = loaded.content.linkedWork
                    if (manifest == null) false else {
                        val outgoingDocument = proDocument
                        val outgoingSession = proSession
                        if (!ownsProCapture(outgoingDocument, outgoingSession)) return@prepareOpenedNamedProject false
                        val catalog = when (val current = nativeStore.recover()) {
                            is NativeWorkResult.Ok -> current.value
                            is NativeWorkResult.Failed -> null
                        }
                        val staged = if (catalog != null) prepareNamedWorkspace(manifest, loaded.project) else null
                        if (catalog == null || staged == null) false
                        else {
                            var transferred = false
                            try {
                                if (workspaceNavigation.current != WorkspaceMode.PRO ||
                                    !ownsProCapture(outgoingDocument, outgoingSession)) false
                                else when (val result = nativeStore.acknowledge(
                                    catalog.revision, staged.work, route = NativeWorkMode.PRO
                                )) {
                                    is NativeWorkResult.Failed -> {
                                        nativeOpenError = nativeWorkMessage(result.reason)
                                        false
                                    }
                                    is NativeWorkResult.Ok -> {
                                        stagedNamedPro = staged.copy(catalog = result.value)
                                        transferred = true
                                        true
                                    }
                                }
                            } finally {
                                if (!transferred) {
                                    staged.photo?.discard()
                                    withContext(NonCancellable) { nativeStore.release(staged.work) }
                                }
                            }
                        }
                    }
                },
                onOpenedNamedProject = { loaded, _ ->
                    val staged = stagedNamedPro
                    stagedNamedPro = null
                    val catalog = staged?.catalog
                    if (staged != null && staged.ref == loaded.project && catalog != null) {
                        nativeCatalog = catalog
                        nativeActive = catalog.active?.let { NativeWorkLoaded(it.ref, staged.work.state) }
                        applyNativeWork(staged.work.stateForInstall(), staged.photo, initialProNotice = "Pro project opened")
                    } else {
                        staged?.photo?.discard()
                    }
                }
            )
        }
        return
    }
    if (workspaceNavigation.current == WorkspaceMode.GIF) {
        GifMakerScreenContent(
            document = gifDocument,
            onDocument = { gifDocument = it },
            onBack = ::leaveWorkspace,
            onSwitch = ::chooseWorkspace,
            session = gifSession,
            onSession = { gifSession = it }
        )
        return
    }
    if (workspaceNavigation.current == WorkspaceMode.COLLAGE) {
        CollageWorkspaceScreenContent(
            document = collageDocument,
            onDocument = { collageDocument = it },
            onBack = ::leaveWorkspace,
            onSwitch = ::chooseWorkspace,
            session = collageSession,
            onSession = { collageSession = it },
            onTrySwitch = { mode, commitPrepared ->
                if (!mode.available || busy || exporting || workspaceNavigation.current != WorkspaceMode.COLLAGE) false
                else if (!commitPrepared()) false
                else {
                    workspaceNavigation = workspaceNavigation.open(mode)
                    true
                }
            }
        )
        return
    }

    hdrMergeToken?.let { launchToken ->
        RegularHdrMergePanel(
            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
            onCancel = { if (hdrMergeToken == launchToken) cancelDeparture() },
            onPrepared = { merged ->
                val pending = pendingDeparture
                if (hdrMergeToken != launchToken || pending == null || pending.token != launchToken ||
                    pending.kind != PhotoDepartureKind.MERGE_HDR || !departureOwned(pending) ||
                    workspaceNavigation.current != WorkspaceMode.PHOTO) {
                    false
                } else {
                    hdrMergeToken = null
                    openPreparedPhoto(PhotoReplacement(merged.uri,
                        precisionFormat = RegularPrecisionFormat.HDR_FLOAT, hdrMerge = merged))
                    true
                }
            }
        )
        return
    }

    focusStackToken?.let { launchToken ->
        RegularFocusStackPanel(
            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
            onCancel = { if (focusStackToken == launchToken) cancelDeparture() },
            onPrepared = { stack ->
                val pending = pendingDeparture
                if (focusStackToken != launchToken || pending == null || pending.token != launchToken ||
                    pending.kind != PhotoDepartureKind.STACK_FOCUS || !departureOwned(pending) ||
                    workspaceNavigation.current != WorkspaceMode.PHOTO) {
                    false
                } else {
                    focusStackToken = null
                    openPreparedPhoto(PhotoReplacement(stack.uri,
                        precisionFormat = RegularPrecisionFormat.FOCUS_FLOAT, focusStack = stack))
                    true
                }
            }
        )
        return
    }

    panoramaToken?.let { launchToken ->
        RegularPanoramaStitchPanel(
            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
            onCancel = { if (panoramaToken == launchToken) cancelDeparture() },
            onPrepared = { stitched ->
                val pending = pendingDeparture
                if (panoramaToken != launchToken || pending == null || pending.token != launchToken ||
                    pending.kind != PhotoDepartureKind.STITCH_PANORAMA || !departureOwned(pending) ||
                    workspaceNavigation.current != WorkspaceMode.PHOTO) {
                    false
                } else {
                    panoramaToken = null
                    openPreparedPhoto(PhotoReplacement(stitched.uri,
                        precisionFormat = RegularPrecisionFormat.PANORAMA_FLOAT, panorama = stitched))
                    true
                }
            }
        )
        return
    }

    if (showCatalog && pendingDeparture == null) {
        val mountedCollectionSelection = catalogCollectionSelectionToken
        val mountedCatalog = catalogSnapshot
        fun ownsCatalogRepairTarget(target: RegularCatalogItemTarget): Boolean =
            showCatalog && pendingDeparture == null && workspaceNavigation.current == WorkspaceMode.PHOTO &&
                !showRegularBatch && !catalogBusy && catalogXmpSelection == null && catalogPickerRequest == null &&
                catalogDuplicateJob == null && catalogDuplicateReport == null && !busy && !exporting &&
                catalogSelectedItem == target.itemId && target.matches(catalogSnapshot?.catalog?.item(target.itemId))
        val mountedUnreadable = catalogUnreadable
        RegularCatalogOverlay(
            snapshot = catalogSnapshot,
            unreadable = mountedUnreadable,
            catalogStore = regularCatalogStore,
            editorSource = sourceUri,
            sourceLimit = CATALOG_MEDIA_LIMIT,
            selectedItemId = catalogSelectedItem,
            selectedCollectionId = catalogSelectedCollection,
            filters = catalogFilters,
            sort = catalogSort,
            status = catalogStatus,
            busy = catalogBusy,
            pickerPending = catalogPickerRequest != null,
            duplicateReport = catalogDuplicateReport,
            showBatch = showRegularBatch,
            backupRequest = regularCatalogBackup,
            xmpSelection = catalogXmpSelection,
            onClose = { showCatalog = false },
            onImportPhotos = { catalogPickerRequest = CatalogPickerRequest(UUID.randomUUID(), CatalogPick.PHOTO) },
            onImportMultiplePhotos = {
                catalogPickerRequest = CatalogPickerRequest(UUID.randomUUID(), CatalogPick.MULTIPLE_PHOTOS)
            },
            onImportDng = { catalogPickerRequest = CatalogPickerRequest(UUID.randomUUID(), CatalogPick.DNG) },
            onImportCameraRaw = {
                catalogPickerRequest = CatalogPickerRequest(UUID.randomUUID(), CatalogPick.CAMERA_RAW)
            },
            onImportMultipleCameraRaw = {
                catalogPickerRequest = CatalogPickerRequest(UUID.randomUUID(), CatalogPick.MULTIPLE_CAMERA_RAW)
            },
            onSelectItem = { if (regularCatalogBackup?.targeted == null) catalogSelectedItem = it },
            onSelectCollection = {
                if (regularCatalogBackup?.targeted == null) {
                    selectRegularCatalogCollection(it)
                    catalogSelectedItem = null
                }
            },
            onOpenItem = { target, originalSource ->
                if (regularCatalogBackup?.targeted == null) openRegularCatalogItem(target, originalSource)
            },
            onAddCurrentPhoto = if (original != null && precisionSource == null && sourceUri != null) ({
                sourceUri?.let { uri -> original?.let { bitmap -> addRegularCatalogPhoto(uri, bitmap) } }
            }) else null,
            offerCurrentEditsCopy = ::offerCurrentCatalogEditsCopy,
            onFindDuplicates = if (catalogDuplicateJob == null) ::findRegularCatalogDuplicates else null,
            onCancelDuplicates = if (catalogDuplicateJob != null && !catalogDuplicateCancelling)
                ::cancelRegularCatalogDuplicateScan else null,
            onCloseDuplicates = { catalogDuplicateReport = null },
            onOpenBatch = { if (regularCatalogBackup?.targeted == null) showRegularBatch = true },
            onCloseBatch = { showRegularBatch = false },
            onOpenBackup = {
                if (regularCatalogBackup == null && showCatalog && !catalogBusy) {
                    if (mountedUnreadable == null && catalogSnapshot != null) {
                        regularCatalogBackup = RegularCatalogBackupRequest()
                    } else if (mountedUnreadable != null && catalogSnapshot == null &&
                        catalogUnreadable == mountedUnreadable) {
                        regularCatalogBackup = RegularCatalogBackupRequest(unreadable = mountedUnreadable)
                    }
                }
            },
            onRepairOriginal = repair@{ target ->
                val expected = mountedCatalog ?: return@repair
                if (regularCatalogBackup != null || catalogSnapshot !== expected || !ownsCatalogRepairTarget(target)) {
                    return@repair
                }
                regularCatalogBackup = RegularCatalogBackupRequest(RegularCatalogTargetedRepair(expected, target))
            },
            onCloseBackup = { request -> if (regularCatalogBackup === request) regularCatalogBackup = null },
            ownsBackupTarget = { request ->
                regularCatalogBackup === request && when {
                    request.unreadable != null -> showCatalog && catalogSnapshot == null &&
                        catalogUnreadable == request.unreadable && pendingDeparture == null &&
                        workspaceNavigation.current == WorkspaceMode.PHOTO
                    else -> request.targeted?.let { ownsCatalogRepairTarget(it.target) } == true
                }
            },
            onRestoreSnapshot = { latest ->
                val recovered = regularCatalogBackup?.unreadable != null
                catalogSnapshot = latest
                catalogUnreadable = null
                if (catalogSelectedItem?.let(latest.catalog::item) == null) catalogSelectedItem = null
                if (catalogSelectedCollection?.let(latest.catalog::collection) == null) selectRegularCatalogCollection(null)
                if (recovered) regularCatalogBackup = null
                catalogStatus = if (recovered) "Catalog recovered. The unreadable file was kept on this device." else null
            },
            ownsXmp = { catalogXmpSelection === it },
            onSelectXmp = selectMetadata@{ selection ->
                if (regularCatalogBackup?.targeted != null || catalogSelectedItem != selection.item.id ||
                    catalogSnapshot?.identity != selection.snapshot.identity) return@selectMetadata
                val previous = catalogXmpSelection
                // An idle XMP review can retarget after the selected row changes.
                if (previous != null && (previous.isWorking || previous.fromOriginal ||
                        selection.fromOriginal || previous.item.id == selection.item.id)) return@selectMetadata
                if (selection.fromOriginal &&
                    (!showCatalog || workspaceNavigation.current != WorkspaceMode.PHOTO ||
                        pendingDeparture != null || showRegularBatch || regularCatalogBackup != null ||
                        catalogPickerRequest != null || catalogDuplicateJob != null ||
                        catalogBusy || busy || exporting)
                ) return@selectMetadata
                catalogXmpSelection = selection
            },
            onCloseXmp = { selection ->
                if (catalogXmpSelection === selection) catalogXmpSelection = null
            },
            onApplyXmp = applyXmp@{ selection, patch ->
                val target = selection.item.target()
                if (catalogXmpSelection !== selection || catalogSelectedItem != target.itemId) return@applyXmp
                catalogXmpSelection = null
                if (catalogSnapshot?.identity != selection.snapshot.identity) {
                    catalogStatus = when (selection.origin) {
                        CatalogMetadataOrigin.ORIGINAL_IPTC ->
                            "The catalog item changed. Reopen its IPTC metadata review."
                        CatalogMetadataOrigin.ORIGINAL_XMP ->
                            "The catalog item changed. Reopen its original XMP metadata review."
                        CatalogMetadataOrigin.SIDECAR ->
                            "The catalog item changed. Reopen its XMP sidecar actions."
                    }
                } else {
                    val success = when (selection.origin) {
                        CatalogMetadataOrigin.ORIGINAL_IPTC -> "IPTC metadata imported."
                        CatalogMetadataOrigin.ORIGINAL_XMP -> "Original XMP metadata imported."
                        CatalogMetadataOrigin.SIDECAR -> "XMP metadata imported."
                    }
                    mutateRegularCatalog(success, selectedTarget = target) { current ->
                        val item = current.item(target.itemId)
                        if (item == null || item != selection.item)
                            RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE)
                        else current.updateItem(item.id, item.version, patch.applyTo(item.metadata))
                    }
                }
            },
            onFilterChange = { catalog, filters ->
                catalogFilters = filters
                reconcileRegularCatalogSelection(catalog)
            },
            onSortChange = { order ->
                if (showCatalog && pendingDeparture == null && !showRegularBatch && regularCatalogBackup == null &&
                    catalogXmpSelection == null && catalogDuplicateReport == null) catalogSort = order
            },
            onMutation = { mutation ->
                mutateRegularCatalog(
                    mutation.success,
                    selectAfter = mutation.selectAfter,
                    selectCollectionAfter = mutation.selectCollectionAfter,
                    selectedTarget = mutation.selectedTarget,
                    selectedCollectionTarget = mutation.selectedCollectionTarget,
                    collectionSelectionToken = mountedCollectionSelection,
                    showMovedFolder = mutation.showMovedFolder,
                    unchanged = mutation.unchanged,
                    change = mutation.change
                )
            }
        )
        return
    }

    // The last processed image may be a cropped preview from another tool.
    // Only attach handles when the matching uncropped image is actually shown.
    val readyCrop = previewState.cropPreview?.takeIf { cropTab && it.source === original && it.edits == previewEdits }
    val selectedImage = when {
        compare && loadedPrecision != null -> precisionBeforeImage ?: if (precisionPreviewDocument == EditDocument() &&
            !widePreviewActive && !hdrPreviewActive) {
            original
        } else {
            // Keep the matching edited geometry visible until the neutral render arrives.
            previewState.processed.takeIf {
                val stamp = previewState.processedStamp
                stamp != null && stamp.source === previewOriginal && stamp.edits == document &&
                    stamp.wideGamut == widePreviewActive && stamp.hdr == hdrPreviewActive
            } ?: original
        }
        hdrPreviewActive -> previewState.processed.takeIf { hdrPreviewReady } ?: original
        widePreviewActive -> previewState.processed.takeIf { widePreviewReady } ?: original
        compare -> previewState.beforeImage ?: original
        precisionSource != null && (previewState.processedStamp?.proof != outputProof ||
            previewState.processedStamp?.wideGamut == true || previewState.processedStamp?.hdr == true) -> original
        else -> readyCrop?.bitmap ?: previewState.processed ?: original
    }
    val cropEditing = readyCrop != null && !compare && !busy && !exporting && zoom <= 1.001f
    val cropInset = if (cropTab) 16.dp else 0.dp
    val cropImageSize = readyCrop?.bitmap?.let { it.width to it.height } ?: original?.let {
        val (width, height) = if (document.quarterTurns % 2 == 0) it.width to it.height else it.height to it.width
        GeometryMath.safeStraightenCrop(width, height, document.straightenDegrees)
    }
    val textEditing = selectedTab == EditTab.TEXT && !compare && !busy && !exporting &&
        zoom <= 1.001f && document.creative.text.getOrNull(creativeTools.textIndex) != null
    val shapeEditing = selectedTab == EditTab.SHAPES && !compare && !busy && !exporting &&
        zoom <= 1.001f && document.creative.shapes.getOrNull(creativeTools.shapeIndex) != null
    val stickerTarget = if (selectedTab == EditTab.STICKERS) creativeTools.selectedSticker(document) else null
    val activeSticker = stickerTarget?.takeIf { !compare && !busy && !exporting && zoom <= 1.001f }
    val drawingActive = selectedTab == EditTab.DRAW && !compare && !busy && !exporting &&
        zoom <= 1.001f
    val activePrivacy = document.privacy.getOrNull(selectedPrivacy)
    val brushSelected = !compare && !busy && !exporting &&
        selectedTab == EditTab.PRIVACY && activePrivacy?.kind?.usesBrush == true
    val privacyRegionSelected = !compare && !busy && !exporting &&
        selectedTab == EditTab.PRIVACY && activePrivacy != null &&
        !activePrivacy.kind.usesBrush && zoom <= 1.001f
    // Keep Sticker placement and its handles clear of the expanded dock.
    // The selection still reserves this space when Before or a busy state hides the handles.
    val controlsInsetCanvas = cropTab || selectedTab == EditTab.PRIVACY || stickerTarget != null

    RegularPhotoWorkspaceFrame(
        showEmptyPhotoFooter = original == null,
        showChrome = chromeVisible || original == null,
        measureExpandedDock = controlsInsetCanvas,
        busy = busy,
        exporting = exporting,
        collageChildTool = selectedTab.takeIf { onDoneCollagePhoto != null },
        standaloneToolScrollKey = if (onDoneCollagePhoto != null) null
            else if (precisionSource == null) selectedTab else dockPrecisionControl.takeIf { recoverStandaloneRegular },
        onHeaderHeight = { topChromeHeight = it },
        onDockHeight = { bottomChromeHeight = it },
        canvas = {
            if (selectedImage != null) {
                val viewportInsets = when {
                    !controlsInsetCanvas -> Modifier
                    chromeVisible -> with(LocalDensity.current) {
                        Modifier.padding(top = topChromeHeight.toDp(), bottom = bottomChromeHeight.toDp())
                    }
                    else -> Modifier.statusBarsPadding().navigationBarsPadding()
                }
                // Put the image and its editing overlays in the same exposed area
                // below the header and above the expanded dock.
                Box(Modifier.fillMaxSize().then(viewportInsets)) {
                    val stableCoordinates = previewState.beforeImage ?: selectedImage
                    Image(
                        bitmap = selectedImage.asImageBitmap(),
                        contentDescription = "Photo editing canvas. Tap to hide or show tools.",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                            .padding(cropInset)
                            .onSizeChanged(::resizeRegularViewport)
                            .semantics {
                                this[RegularCanvasViewportKey] = currentRegularViewport()
                                stateDescription = if (chromeVisible) "Editing controls shown" else "Editing controls hidden"
                                onClick(label = if (chromeVisible) "Hide editing controls" else "Show editing controls") {
                                    chromeVisible = !chromeVisible
                                    true
                                }
                            }
                            .pointerInput(selectedImage) {
                                detectTapGestures(onTap = { chromeVisible = !chromeVisible })
                            }
                            .pointerInput(selectedImage, brushSelected) {
                                detectTransformGestures { _, pan, pinch, _ ->
                                    if (!brushSelected && (!cropTab || compare) && !textEditing &&
                                        !shapeEditing && !drawingActive) {
                                        transformPhoto(pinch, pan, size.width.toFloat(), size.height.toFloat())
                                    }
                                }
                            }
                            .graphicsLayer {
                                scaleX = zoom
                                scaleY = zoom
                                translationX = panX
                                translationY = panY
                            }
                    )
                    val privacyProjection = if (brushSelected || privacyRegionSelected) {
                        val input = original
                        if (input != null && activePrivacy != null)
                            PrivacyMath.projection(input.width, input.height, document, activePrivacy)
                        else null
                    } else null
                    if (brushSelected && activePrivacy != null) {
                        val guideStrokes = if (privacyProjection == null) activePrivacy.strokes
                            else activePrivacy.strokes.map { stroke ->
                                stroke.copy(points = stroke.points.map(privacyProjection::toView))
                            }
                        BrushOverlay(
                            bitmapWidth = stableCoordinates.width,
                            bitmapHeight = stableCoordinates.height,
                            mask = LocalMask(
                                kind = MaskKind.BRUSH,
                                strokes = guideStrokes,
                                radius = activePrivacy.brushSize * (privacyProjection?.radiusScale ?: 1f),
                                feather = activePrivacy.feather
                            ),
                            enabled = !busy,
                            onStart = ::startPaint,
                            onContinue = ::continuePaint,
                            onFinish = ::finishPaint,
                            onTap = { chromeVisible = !chromeVisible },
                            showGuides = !editingBlurBrush,
                            onCancel = ::cancelPaint,
                            zoom = zoom,
                            pan = Offset(panX, panY),
                            onTransform = ::transformPhoto
                        )
                    }
                    if (privacyRegionSelected && activePrivacy != null) {
                        PrivacyRegionOverlay(
                            imageWidth = stableCoordinates.width,
                            imageHeight = stableCoordinates.height,
                            mark = activePrivacy,
                            projection = privacyProjection,
                            canMove = true,
                            showGuides = true,
                            onMove = ::movePrivacy,
                            onFinished = ::finishSlide,
                            onTap = { chromeVisible = !chromeVisible },
                            onCanceled = { cancelDraft() },
                            targetKey = Triple(photoOwnerId, selectedPrivacy, gestureEpoch)
                        )
                    }
                    if (cropEditing) {
                        CropFrameOverlay(
                            imageWidth = selectedImage.width,
                            imageHeight = selectedImage.height,
                            frame = CropMath.displayFrame(selectedImage.width, selectedImage.height, document),
                            aspectRatio = document.crop.ratio.takeIf {
                                document.cropFrameRatioLocked || document.cropFrame == null
                            },
                            imageInset = cropInset,
                            showGuides = true,
                            onChange = ::moveCrop,
                            onFinished = ::finishSlide,
                            onCanceled = { cancelDraft() },
                            onTap = { chromeVisible = !chromeVisible },
                            targetKey = photoOwnerId to gestureEpoch
                        )
                    }
                    if (textEditing) {
                        val layer = document.creative.text.getOrNull(creativeTools.textIndex)
                        if (layer != null) EditableObjectOverlay(
                            imageWidth = stableCoordinates.width,
                            imageHeight = stableCoordinates.height,
                            centerX = layer.x, centerY = layer.y,
                            width = layer.width, height = layer.height,
                            showGuides = true,
                            onChanged = ::moveCreative,
                            onFinished = ::finishSlide,
                            onTap = { chromeVisible = !chromeVisible },
                            onCanceled = { cancelDraft() },
                            targetKey = listOf(photoOwnerId, selectedTab, if (textEditing) creativeTools.textIndex else creativeTools.shapeIndex, gestureEpoch)
                        )
                    }
                    activeSticker?.let { layer ->
                        val stickerOwner = WorkspaceOperationToken(photoOwnerId, contentRevision)
                        val stickerEpoch = gestureEpoch
                        val stickerSelection = stickerSelectionGeneration
                        val stickerDocument = document
                        RegularStickerTransformOverlay(
                            imageWidth = stableCoordinates.width,
                            imageHeight = stableCoordinates.height,
                            item = layer,
                            targetKey = listOf(photoOwnerId, layer.id, gestureEpoch),
                            onBegin = ::beginStickerCanvasEdit,
                            onTransformStep = transform@{ next ->
                                if (photoOwnerId != stickerOwner.ownerId || contentRevision != stickerOwner.contentRevision ||
                                    gestureEpoch != stickerEpoch || stickerSelectionGeneration != stickerSelection ||
                                    document !== stickerDocument || compare || zoom > 1.001f || showCatalog ||
                                    stickerPickerToken != null || tileExit != null || showSaveLook || showSaveProject ||
                                    showProjects || photoRetryIntent != null || photoCollision != null) {
                                    return@transform false
                                }
                                val edit = beginStickerCanvasEdit(layer.id) ?: return@transform false
                                edit.update(next)
                                edit.finish(false)
                                true
                            },
                            onTap = { chromeVisible = !chromeVisible }
                        )
                    }
                    if (shapeEditing) {
                        val layer = document.creative.shapes.getOrNull(creativeTools.shapeIndex)
                        if (layer != null) EditableObjectOverlay(
                            imageWidth = stableCoordinates.width,
                            imageHeight = stableCoordinates.height,
                            centerX = layer.x, centerY = layer.y,
                            width = layer.width, height = layer.height,
                            showGuides = true,
                            onChanged = ::moveCreative,
                            onFinished = ::finishSlide,
                            onTap = { chromeVisible = !chromeVisible },
                            onCanceled = { cancelDraft() },
                            targetKey = listOf(photoOwnerId, selectedTab, if (textEditing) creativeTools.textIndex else creativeTools.shapeIndex, gestureEpoch),
                            rotation = layer.rotation
                        )
                    }
                    if (drawingActive) {
                        DrawTouchOverlay(
                            imageWidth = stableCoordinates.width,
                            imageHeight = stableCoordinates.height,
                            ink = currentInk,
                            onStart = ::startInk,
                            onMove = ::continueInk,
                            onFinish = ::finishInk,
                            onTap = { chromeVisible = !chromeVisible },
                            onCancel = ::cancelInk,
                            onPointTap = if (creativeTools.transformInk) { point ->
                                val aspect = stableCoordinates.width.toFloat() / stableCoordinates.height
                                if (!busy && !exporting && !compare && selectedTab == EditTab.DRAW) {
                                    InkMath.beginMove(document.creative.strokes, point, aspect)?.let { selection ->
                                        inkTransform = InkTransformRequest(
                                            photoOwnerId, contentRevision, document, selection.index, aspect)
                                    }
                                }
                            } else null
                        )
                    }
                }
            } else {
                Text("Choose Options → New Photo to begin.", color = EditorMuted,
                    modifier = Modifier.padding(28.dp))
            }
        },
        header = {
            val hasPhoto = original != null && sourceUri != null
            val isHdrSource = precisionSource is RegularHdrLinearSource
            val isHdrMerge = precisionSource is RegularHdrSource
            val isFocusStack = precisionSource is RegularFocusSource
            val isPanorama = precisionSource is RegularPanoramaSource
            val photoReason = "Open a photo first."
            val child = onDoneCollagePhoto != null
            val canDelete = if (child) onDeleteCollageWork != null else hasPhoto
            EditorWorkspaceHeader(
                workspace = WorkspaceMode.PHOTO,
                commands = buildList {
                    add(WorkspaceCommand(WorkspaceCommandId.NEW, "New Photo", onInvoke = ::openPicker))
                    if (!child && recoverStandaloneRegular) {
                        add(WorkspaceCommand(WorkspaceCommandId.OPEN_MEDIA, "Open 16-bit PNG…") {
                            requestDeparture(PhotoDepartureKind.PICK_PRECISION, null, null)
                        })
                        add(WorkspaceCommand(WorkspaceCommandId.OPEN_SECONDARY_MEDIA, "Open DNG…") {
                            requestDeparture(PhotoDepartureKind.PICK_DNG, null, null)
                        })
                        add(WorkspaceCommand(WorkspaceCommandId.VIEW_DNG_PREVIEW, "View DNG embedded preview…") {
                            if (!busy && !exporting && pendingDeparture == null && switchRequest == null && gestureStart == null) {
                                dngPreviewToken = WorkspaceOperationToken(photoOwnerId, contentRevision)
                            }
                        })
                        add(WorkspaceCommand(WorkspaceCommandId.OPEN_CAMERA_RAW, "Open Nikon D1H NEF…") {
                            requestDeparture(PhotoDepartureKind.PICK_NEF, null, null)
                        })
                        add(WorkspaceCommand(WorkspaceCommandId.OPEN_NIKON_D2H_RAW, "Open Nikon D2H NEF…") {
                            requestDeparture(PhotoDepartureKind.PICK_NIKON_D2H, null, null)
                        })
                        add(WorkspaceCommand(WorkspaceCommandId.OPEN_CANON_350D_RAW, "Open Canon EOS 350D CR2…") {
                            requestDeparture(PhotoDepartureKind.PICK_CANON_350D, null, null)
                        })
                        add(WorkspaceCommand(WorkspaceCommandId.OPEN_CANON_400D_RAW, "Open Canon EOS 400D CR2…") {
                            requestDeparture(PhotoDepartureKind.PICK_CANON_400D, null, null)
                        })
                        add(WorkspaceCommand(WorkspaceCommandId.OPEN_CANON_450D_RAW, "Open Canon EOS 450D CR2…") {
                            requestDeparture(PhotoDepartureKind.PICK_CANON_450D, null, null)
                        })
                        add(WorkspaceCommand(WorkspaceCommandId.OPEN_CANON_40D_RAW, "Open Canon EOS 40D CR2…") {
                            requestDeparture(PhotoDepartureKind.PICK_CANON_40D, null, null)
                        })
                        add(WorkspaceCommand(WorkspaceCommandId.OPEN_CANON_30D_RAW, "Open Canon EOS 30D CR2…") {
                            requestDeparture(PhotoDepartureKind.PICK_CANON_30D, null, null)
                        })
                        add(WorkspaceCommand(WorkspaceCommandId.OPEN_CANON_500D_RAW, "Open Canon 500D, T1i or Kiss X3 CR2…") {
                            requestDeparture(PhotoDepartureKind.PICK_CANON_500D, null, null)
                        })
                        add(WorkspaceCommand(WorkspaceCommandId.OPEN_CANON_1000D_RAW, "Open Canon EOS 1000D CR2…") {
                            requestDeparture(PhotoDepartureKind.PICK_CANON_1000D, null, null)
                        })
                        add(WorkspaceCommand(WorkspaceCommandId.OPEN_CANON_20D_RAW, "Open Canon EOS 20D CR2…") {
                            requestDeparture(PhotoDepartureKind.PICK_CANON_20D, null, null)
                        })
                        add(WorkspaceCommand(WorkspaceCommandId.OPEN_SONY_A7S_III_RAW, "Open Sony A7S III ARW…") {
                            requestDeparture(PhotoDepartureKind.PICK_SONY_A7S_III, null, null)
                        })
                        add(WorkspaceCommand(WorkspaceCommandId.OPEN_TERTIARY_MEDIA, "Open 16-bit TIFF…") {
                            requestDeparture(PhotoDepartureKind.PICK_TIFF, null, null)
                        })
                        add(WorkspaceCommand(WorkspaceCommandId.OPEN_HDR, "Merge HDR…") {
                            requestDeparture(PhotoDepartureKind.MERGE_HDR, null, null)
                        })
                        add(WorkspaceCommand(WorkspaceCommandId.OPEN_FOCUS, "Focus stack…") {
                            requestDeparture(PhotoDepartureKind.STACK_FOCUS, null, null)
                        })
                        add(WorkspaceCommand(WorkspaceCommandId.OPEN_PANORAMA, "Stitch panorama…") {
                            requestDeparture(PhotoDepartureKind.STITCH_PANORAMA, null, null)
                        })
                        add(WorkspaceCommand(WorkspaceCommandId.OPEN_HDR_PQ_PNG, "Open HDR PQ PNG…") {
                            requestDeparture(PhotoDepartureKind.PICK_HDR_PQ, null, null)
                        })
                    }
                    add(WorkspaceCommand(WorkspaceCommandId.OPEN_PROJECT,
                        if (child) "Open photo project…" else "Open project…", onInvoke = ::openProjects))
                    if (!child && recoverStandaloneRegular) {
                        add(WorkspaceCommand(WorkspaceCommandId.OPEN_CATALOG, "Catalog…",
                            onInvoke = ::refreshRegularCatalog))
                    }
                    if (isFocusStack) {
                        add(WorkspaceCommand(WorkspaceCommandId.FOCUS_MAP, "Focus source map") {
                            if (!busy && !exporting && !cancelDraft()) {
                                focusMapToken = WorkspaceOperationToken(photoOwnerId, contentRevision)
                            }
                        })
                    }
                    if (isPanorama) {
                        add(WorkspaceCommand(WorkspaceCommandId.PANORAMA_PLACEMENT, "Panorama placement") {
                            if (!busy && !exporting && !cancelDraft()) {
                                panoramaPlacementToken = WorkspaceOperationToken(photoOwnerId, contentRevision)
                            }
                        })
                    }
                    add(WorkspaceCommand(WorkspaceCommandId.SAVE,
                        if (child) "Save photo project" else "Save project", hasPhoto,
                        if (hasPhoto) null else photoReason, onInvoke = { saveProject() }))
                    add(WorkspaceCommand(WorkspaceCommandId.SAVE_AS,
                        if (child) "Save photo project as…" else "Save project as…", hasPhoto,
                        if (hasPhoto) null else photoReason, onInvoke = { saveProject(true) }))
                    add(WorkspaceCommand(WorkspaceCommandId.EXPORT, "Export image…",
                        hasPhoto && !child && !isHdrSource, when {
                            child -> "Choose Done and export from the collage."
                            !hasPhoto -> photoReason
                            isHdrMerge -> "Save this HDR merge as a project to keep its scene-linear values."
                            isHdrSource -> "Choose an HDR PQ or tone-mapped SDR export for this source."
                            else -> null
                        }, onInvoke = {
                            val precision = precisionSource
                            if (precision == null) photoExport.openDialog()
                            else if (precision !is RegularHdrLinearSource) photoExport.requestPrecision(
                                sourceUri, precision.identity, document, photoOwnerId, precision.format,
                                protectCatalogOriginal = protectCurrentCatalogPrecision(),
                                layeredPrecisionParent = currentLayeredExportParent()
                            )
                        }))
                    if (hasPhoto && !child && isHdrSource) {
                        add(WorkspaceCommand(WorkspaceCommandId.EXPORT_ALTERNATE, "Export tone-mapped SDR…") {
                            if (!busy && !exporting && pendingDeparture == null && switchRequest == null && gestureStart == null) {
                                hdrSdrExportToken = WorkspaceOperationToken(photoOwnerId, contentRevision)
                            }
                        })
                    }
                    if (hasPhoto && !child && precisionSource != null && !isHdrSource) {
                        add(WorkspaceCommand(WorkspaceCommandId.EXPORT_ALTERNATE, "Export 16-bit TIFF…") {
                            if (!busy && !exporting && !cancelDraft()) {
                                tiffExportToken = WorkspaceOperationToken(photoOwnerId, contentRevision)
                            }
                        })
                    }
                    if (!child && recoverStandaloneRegular) {
                        add(WorkspaceCommand(WorkspaceCommandId.REGULAR_PHOTO_PACKAGES, "Photo packages…") {
                            if (!busy && !exporting && pendingDeparture == null && switchRequest == null &&
                                photoPackageTransfer == null && !cancelDraft()) {
                                photoPackageChoice = WorkspaceOperationToken(photoOwnerId, contentRevision)
                            }
                        })
                    }
                    val sharpenablePng = precisionSource?.identity?.let {
                        PrecisionPng16.supportsStandardDimensions(it.width, it.height)
                    } == true
                    if (hasPhoto && !child && !isHdrSource && sharpenablePng) {
                        add(WorkspaceCommand(WorkspaceCommandId.EXPORT_SHARPENED_PNG, "Export sharpened 16-bit PNG…") {
                            val precision = precisionSource
                            if (!busy && !exporting && pendingDeparture == null && switchRequest == null &&
                                gestureStart == null && precision != null && precision !is RegularHdrLinearSource &&
                                !cancelDraft()) {
                                photoExport.requestPrecision(sourceUri, precision.identity, document, photoOwnerId,
                                    precision.format, sharpenPngOutput = true,
                                    protectCatalogOriginal = protectCurrentCatalogPrecision(),
                                    layeredPrecisionParent = currentLayeredExportParent())
                            }
                        })
                    }
                    if (hasPhoto && !child && precisionSource?.sizedExportProfile(document) != null) {
                        val target = WorkspaceOperationToken(photoOwnerId, contentRevision)
                        add(WorkspaceCommand(WorkspaceCommandId.EXPORT_RESIZED_PRECISION, "Export resized 16-bit…") {
                            if (!busy && !exporting && pendingDeparture == null && switchRequest == null &&
                                gestureStart == null && target.ownerId == photoOwnerId &&
                                target.contentRevision == contentRevision && precisionSource?.sizedExportProfile(document) != null) {
                                sizedPrecisionExportToken = target
                            }
                        })
                    }
                    if (hasPhoto && !child && isHdrSource) {
                        add(WorkspaceCommand(WorkspaceCommandId.EXPORT_HDR_PQ_PNG, "Export HDR PQ PNG…") {
                            if (!busy && !exporting && pendingDeparture == null && switchRequest == null && !cancelDraft()) {
                                hdrPqExportToken = WorkspaceOperationToken(photoOwnerId, contentRevision)
                            }
                        })
                    }
                    if (hasPhoto && !child && precisionSource?.inputWorkingProfile() != null) {
                        fun exportDisplayP3Png(sharpenOutput: Boolean) {
                            val precision = precisionSource?.takeIf { it.inputWorkingProfile() != null }
                            if (!busy && !exporting && pendingDeparture == null && switchRequest == null &&
                                gestureStart == null && precision != null && (!sharpenOutput || sharpenablePng) &&
                                !cancelDraft()) {
                                photoExport.requestDisplayP3Png(
                                    sourceUri, precision.identity, document, photoOwnerId, precision.format, sharpenOutput,
                                    layeredPrecisionParent = currentLayeredExportParent()
                                )
                            }
                        }
                        add(WorkspaceCommand(WorkspaceCommandId.EXPORT_DISPLAY_P3_PNG, "Export Display P3 16-bit PNG…") {
                            exportDisplayP3Png(false)
                        })
                        if (sharpenablePng) {
                            add(WorkspaceCommand(
                                WorkspaceCommandId.EXPORT_SHARPENED_DISPLAY_P3_PNG,
                                "Export sharpened Display P3 16-bit PNG…"
                            ) { exportDisplayP3Png(true) })
                        }
                    }
                    add(WorkspaceCommand(WorkspaceCommandId.RESET, "Reset all edits…", hasPhoto,
                        if (hasPhoto) null else photoReason, onInvoke = { showPhotoReset = true }))
                    add(WorkspaceCommand(WorkspaceCommandId.DELETE, "Delete", canDelete,
                        when {
                            canDelete -> null
                            child -> "Return to the collage to delete it."
                            else -> "There is no working photo to delete."
                        },
                        onInvoke = {
                            if (child) onDeleteCollageWork?.invoke() else { photoDeleteError = null; showPhotoDelete = true }
                        }))
                    add(WorkspaceCommand(WorkspaceCommandId.HELP, "Help", onInvoke = { showPhotoHelp = true }))
                },
                canUndo = history.undo.isNotEmpty(), canRedo = history.redo.isNotEmpty(),
                onUndo = undo@{
                    if (tilePublishing()) return@undo
                    history.undo(document)?.let { (previous, changes) ->
                        document = previous; history = changes
                        contentRevision += 1; activeLook = "custom"
                    }
                },
                onRedo = redo@{
                    if (tilePublishing()) return@redo
                    history.redo(document)?.let { (next, changes) ->
                        document = next; history = changes
                        contentRevision += 1; activeLook = "custom"
                    }
                },
                onChooseWorkspace = ::chooseWorkspace,
                menuExpanded = optionsExpanded, onMenuExpandedChange = { optionsExpanded = it },
                enabled = !busy && !exporting && gestureStart == null,
                onBack = if (child) ::requestTileBack else if (hasPhoto ||
                    workspaceNavigation.previewBack() != null) ::requestRegularBack else null,
                workspaceSelectionEnabled = !child || onRequestCollageWorkspace != null,
                deleteScope = if (child) "Clears the entire working collage and its pending photo edits." else null,
                exportDetail = if (hasPhoto && !child && precisionSource != null && !isHdrSource) {
                    "16-bit PNG. For TIFF, use Export 16-bit TIFF."
                } else null
            )
            if (isHdrSource) {
                val sourceLabel = if (isHdrMerge) "Scene-linear HDR" else "HDR PQ source"
                val previewLabel = if (hdrPreviewReady) "HDR preview" else "SDR preview"
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("$sourceLabel · $previewLabel", color = EditorWhite, fontSize = 12.sp,
                        modifier = Modifier.weight(1f))
                    if (hdrPreviewSupported && outputProof == null) {
                        TextButton(onClick = {
                            if (precisionSource === loadedPrecision && previewHostActive) {
                                hdrPreviewRequested = !hdrPreviewRequested
                                if (hdrPreviewRequested) widePreviewRequested = false
                            }
                        }, enabled = !busy && !exporting && gestureStart == null && previewHostActive,
                            modifier = Modifier.testTag("regular-live-hdr-preview")) {
                            Text(if (hdrPreviewRequested) "Show SDR" else "Show HDR")
                        }
                    }
                }
            }
            if (isFocusStack) Text("Focus stack · Source map retained", color = EditorWhite,
                fontSize = 12.sp, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
            if (isPanorama) Text("Panorama · Planar stitch", color = EditorWhite,
                fontSize = 12.sp, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
            val completedExport = photoExport.completedMessage(photoOwnerId, sourceUri, document)
            val chromeNotice = notice.ifEmpty { completedExport.orEmpty() }
            if (chromeNotice.isNotEmpty()) {
                val marker = if (chromeNotice == completedExport) Modifier.testTag("regular-export-completion") else Modifier
                Text(chromeNotice, color = EditorWhite, fontSize = 12.sp,
                    modifier = marker.fillMaxWidth().padding(horizontal = 12.dp))
            }
        },
        dock = {
            if (original != null && photoToolsExpanded && precisionSource != null) {
                val developOwner = photoOwnerId
                val developSource = precisionSource
                val developRevision = contentRevision
                val developEpoch = gestureEpoch
                fun ownsDevelopInput(): Boolean =
                    photoOwnerId == developOwner && precisionSource === developSource &&
                        contentRevision == developRevision && gestureEpoch == developEpoch &&
                        photoToolsExpanded && !busy && !exporting && pendingDeparture == null &&
                        !showCatalog && workspaceNavigation.current == WorkspaceMode.PHOTO
                fun ownsVisibleProofHost(): Boolean =
                    ownsDevelopInput() && chromeVisible && original != null && !optionsExpanded && switchRequest == null &&
                        !photoExport.dialogVisible && !photoExport.recoveryVisible
                val rawLookInput = developSource?.format?.let {
                    it == RegularPrecisionFormat.DNG || RegularRawCameraCapability.forFormat(it) != null
                } == true
                val lookProfile = developSource?.inputWorkingProfile() ?: RegularWorkingProfile.SRGB.takeIf { rawLookInput }
                val retainDevelopControl = recoverStandaloneRegular && onDoneCollagePhoto == null
                key(developOwner) {
                    RegularDevelopDock(
                        document = document, enabled = !busy && !exporting,
                        proof = outputProof,
                        proofReady = original?.let {
                            previewState.processedStamp == PreviewStamp(it, document, outputProof, widePreviewActive)
                        } == true,
                        lookAccess = lookProfile?.let { profile ->
                            val ownsLookInput = {
                                ownsDevelopInput() && gestureStart == null && switchRequest == null
                            }
                            RegularDevelopLookAccess(profile, document, ownsLookInput, raw = rawLookInput) { look, scopes ->
                                ownsLookInput() && look.matches(profile, document, rawLookInput) &&
                                    commit(look.applyTo(document, scopes))
                            }
                        },
                        onProofChange = { if (ownsVisibleProofHost()) outputProof = it },
                        onCancel = { if (ownsDevelopInput()) cancelDraft() },
                        readSelectedControl = if (retainDevelopControl) ({ dockPrecisionControl }) else null,
                        onSelectControl = if (retainDevelopControl) {
                            { control ->
                                if (!ownsVisibleProofHost()) false else {
                                    cancelDraft()
                                    dockPrecisionControl = control
                                    true
                                }
                            }
                        } else null,
                        onCommit = { if (ownsDevelopInput()) commit(it) },
                        onSlide = { if (ownsDevelopInput()) slide(it) },
                        onFinish = { if (ownsDevelopInput()) finishSlide() },
                        onAutoWhiteBalance = {
                            if (ownsDevelopInput()) developSource?.let { autoPrecisionAdjust(it, whiteBalance = true) }
                        },
                        onAutoTone = {
                            if (ownsDevelopInput()) developSource?.let { autoPrecisionAdjust(it, whiteBalance = false) }
                        },
                        inputProfile = precisionSource?.inputWorkingProfile(),
                        assignedSourceProfile = developSource?.identity?.assignedSourceProfile,
                        onWorkingProfileCommit = { if (ownsVisibleProofHost()) commit(it) },
                        widePreviewRequested = widePreviewRequested,
                        widePreviewActive = widePreviewActive,
                        widePreviewReady = widePreviewReady,
                        widePreviewBefore = wideBefore,
                        onWidePreviewChange = { requested ->
                            if (ownsVisibleProofHost()) {
                                widePreviewRequested = requested
                                if (requested) hdrPreviewRequested = false
                            }
                        },
                        onHdrMotion = if (developSource is RegularHdrSource && standaloneRegularRoot() != null) {
                            {
                                if (ownsDevelopInput() && switchRequest == null && !cancelDraft()) {
                                    hdrMotionToken = WorkspaceOperationToken(developOwner, developRevision)
                                }
                            }
                        } else null,
                        lensCalibrationAccess = precisionSource?.takeIf { it.format.supportsLensCalibration() }?.let {
                            RegularLensProfileAccess(
                                target = ::currentLensCalibrationTarget,
                                apply = { target, profile ->
                                    val lens = document.precisionLens
                                    ownsDevelopInput() && currentLensCalibrationTarget() == target && commit(document.copy(
                                        precisionLens = lens.copy(
                                            calibrationProfile = profile,
                                            useVignetteWithCalibration = lens.useVignetteWithCalibration && profile == lens.calibrationProfile,
                                            useFringeWithCalibration = lens.useFringeWithCalibration && profile == lens.calibrationProfile,
                                        useDistortionWithCalibration =
                                            lens.useDistortionWithCalibration && profile == lens.calibrationProfile
                                        )
                                    ))
                                },
                                setOption = setOption@{ target, option, enabled ->
                                    val lens = document.precisionLens
                                    if (!ownsVisibleProofHost() || currentLensCalibrationTarget() != target ||
                                        showSaveProject || showProjects || showPhotoHelp || showPhotoReset ||
                                        showPhotoDelete || tileExit != null || showRegularExit || photoCollision != null ||
                                        photoRetryIntent != null || dngPreviewToken != null || tiffExportToken != null ||
                                        sizedPrecisionExportToken != null ||
                                        photoPackageChoice != null || photoPackageTransfer != null ||
                                        lens.calibrationProfile == null) return@setOption false
                                    val next = when (option) {
                                        RegularCalibratedLensOption.VIGNETTE -> lens.copy(useVignetteWithCalibration = enabled)
                                        RegularCalibratedLensOption.FRINGE -> {
                                            if (enabled && !lens.calibratedFringeAvailable) return@setOption false
                                            lens.copy(useFringeWithCalibration = enabled)
                                        }
                                        RegularCalibratedLensOption.DISTORTION -> {
                                            if (enabled && !lens.calibratedDistortionAvailable) return@setOption false
                                            lens.copy(useDistortionWithCalibration = enabled)
                                        }
                                    }
                                    next != lens && commit(document.copy(precisionLens = next))
                                }
                            )
                        }
                    )
                }
            } else if (original != null && photoToolsExpanded) {
                val stickerSliderDraft = if (selectedTab == EditTab.STICKERS) {
                    val draft = remember { mutableStateOf<EditDocument?>(null) }
                    DisposableEffect(Unit) {
                        onDispose {
                            if (gestureStart != null && document === draft.value) cancelDraft()
                            stickerSelectionGeneration += 1
                        }
                    }
                    draft
                } else null
                if (selectedTab == EditTab.DRAW) {
                    DisposableEffect(Unit) {
                        onDispose { drawToolGeneration += 1 }
                    }
                }
                if (selectedTab == EditTab.PRIVACY) {
                    DisposableEffect(Unit) {
                        onDispose { privacyToolGeneration += 1 }
                    }
                }
                val dockOwner = photoOwnerId
                val dockRevision = contentRevision
                val dockDocument = document
                val dockTab = selectedTab
                val collageCropMount = if (dockTab == EditTab.CROP && onDoneCollagePhoto != null) {
                    val mounted = remember { mutableStateOf(true) }
                    DisposableEffect(Unit) {
                        onDispose { mounted.value = false }
                    }
                    mounted
                } else null
                val anchorsDevelopControl = when (dockTab) {
                    EditTab.LIGHT, EditTab.COLOR, EditTab.DETAIL, EditTab.EFFECTS, EditTab.GRADE,
                    EditTab.CURVES, EditTab.FRAMES, EditTab.MIXER -> true
                    else -> false
                }
                val shapeSelection = creativeTools.shapeIndex
                val dockStickerId = creativeTools.selectedSticker(dockDocument)?.id
                val dockStickerSelection = stickerSelectionGeneration
                val captionSelection = creativeTools.textIndex
                val captionTool = paragraphToolGeneration
                val privacySelection = selectedPrivacy
                val privacyTool = privacyToolGeneration
                val dockGesture = gestureEpoch
                val drawTool = drawToolGeneration
                val dockSource = original
                fun ownsDockWorkspace(): Boolean =
                    photoOwnerId == dockOwner && contentRevision == dockRevision &&
                        original === dockSource && precisionSource == null && selectedTab == dockTab &&
                        gestureEpoch == dockGesture && photoToolsExpanded && chromeVisible &&
                        workspaceNavigation.current == WorkspaceMode.PHOTO && !busy && !exporting &&
                        pendingDeparture == null && switchRequest == null && !optionsExpanded &&
                        tileExit == null && !showRegularExit &&
                        !showCatalog && !showTextDialog && !showSaveProject && !showSaveLook && !showProjects &&
                        !showPhotoReset && !showPhotoDelete && !showPhotoHelp && photoCollision == null &&
                        photoRetryIntent == null && !photoExport.dialogVisible && !photoExport.recoveryVisible
                fun ownsDockTarget(): Boolean = document === dockDocument && ownsDockWorkspace()
                fun ownsDockSlide(): Boolean = when {
                    collageCropMount != null -> collageCropMount.value && ownsDockWorkspace()
                    anchorsDevelopControl -> ownsDockWorkspace()
                    stickerSliderDraft != null -> ownsDockWorkspace() && dockStickerId != null &&
                        stickerSelectionGeneration == dockStickerSelection &&
                        creativeTools.selectedSticker(document)?.id == dockStickerId && stickerPickerToken == null
                    else -> true
                }
                fun ownsPrivacyTarget(): Boolean =
                    dockTab == EditTab.PRIVACY && ownsDockTarget() &&
                        privacyToolGeneration == privacyTool && selectedPrivacy == privacySelection
                val retainsDockTargets = onCollageChildCheckpoint != null ||
                    (recoverStandaloneRegular && onDoneCollagePhoto == null)
                val stickerSliderOwner = if (stickerSliderDraft != null) {
                    remember(dockOwner, dockRevision, dockGesture, dockStickerSelection, dockStickerId) { Any() }
                } else null
                val displayedLookLibrary = savedLookLibrary
                val displayedActiveLook = activeLook.takeUnless { key ->
                    key.startsWith("saved-") && displayedLookLibrary.looks.none {
                        key == "saved-" + it.name && document.grade == it.grade
                    }
                } ?: "custom"
                CompositionLocalProvider(LocalStickerSliderOwner provides stickerSliderOwner) {
                    RegularPhotoDock(
                        state = RegularDockState(
                            tab = selectedTab,
                            document = document,
                            original = dockSource,
                            thumbnails = previewState.filterThumbs,
                            savedLooks = displayedLookLibrary.looks,
                            savedLookRevision = displayedLookLibrary.revision,
                            activeLook = displayedActiveLook,
                            busy = busy || exporting,
                            privacyIndex = selectedPrivacy,
                            isStandalone = onDoneCollagePhoto == null,
                            showHistogram = false,
                            creativeTool = creativeTools,
                            cropSize = cropImageSize,
                            lookSource = sourceUri,
                            frameOwnerRevision = if (dockTab == EditTab.FRAMES) dockOwner to dockRevision else null,
                            mixerTarget = dockMixerTarget,
                            developTarget = dockDevelopTarget,
                            frameControl = dockFrameControl,
                            cropAdjustment = dockCropAdjustment,
                            curveGestureEpoch = if (onDoneCollagePhoto != null && dockTab == EditTab.CURVES) {
                                dockGesture
                            } else null
                        ),
                        actions = RegularDockActions(
                            onTab = {
                                cancelDraft()
                                if (selectedTab != it && (selectedTab == EditTab.STICKERS || it == EditTab.STICKERS)) {
                                    stickerSelectionGeneration += 1
                                }
                                if (selectedTab != it && (selectedTab == EditTab.TEXT || it == EditTab.TEXT)) {
                                    paragraphToolGeneration += 1
                                }
                                if (selectedTab != it && (selectedTab == EditTab.DRAW || it == EditTab.DRAW)) {
                                    drawToolGeneration += 1
                                }
                                if (selectedTab != it && (selectedTab == EditTab.PRIVACY || it == EditTab.PRIVACY)) {
                                    privacyToolGeneration += 1
                                }
                                if (selectedTab == EditTab.MIXER && it != EditTab.MIXER) dockMixerTarget = null
                                if (selectedTab != it) {
                                    dockDevelopTarget = null
                                    dockFrameControl = null
                                    dockCropAdjustment = null
                                }
                                selectedTab = it
                                if (it == EditTab.PRIVACY || it == EditTab.TEXT || it == EditTab.DRAW ||
                                    it == EditTab.SHAPES || it == EditTab.CROP || it == EditTab.STICKERS) {
                                    zoom = 1f
                                    panX = 0f
                                    panY = 0f
                                }
                            },
                            onSelectPrivacy = { index ->
                                if (ownsPrivacyTarget() && index in dockDocument.privacy.indices) {
                                    cancelDraft()
                                    if (selectedPrivacy != index) privacyToolGeneration += 1
                                    selectedPrivacy = index
                                }
                            },
                            onAddPrivacy = { kind -> if (ownsPrivacyTarget()) addPrivacy(kind) },
                            onDeletePrivacy = { if (ownsPrivacyTarget()) removePrivacy() },
                            onUndoPrivacyStroke = { if (ownsPrivacyTarget()) privacyStrokeEdit(false) },
                            onClearPrivacy = { if (ownsPrivacyTarget()) privacyStrokeEdit(true) },
                            onCommit = commitDock@{ next ->
                                if (collageCropMount != null &&
                                    (!collageCropMount.value || !ownsDockTarget())) return@commitDock
                                if (dockTab == EditTab.PRIVACY && !ownsPrivacyTarget()) return@commitDock
                                if (anchorsDevelopControl && !ownsDockTarget()) return@commitDock
                                if (dockTab == EditTab.DRAW &&
                                    (!ownsDockTarget() || gestureStart != null || liveGesture || painting ||
                                        drawToolGeneration != drawTool)) return@commitDock
                                if (commit(next)) activeLook = "custom"
                            },
                            onSlide = slideDock@{ next ->
                                if (!ownsDockSlide()) return@slideDock
                                if (stickerSliderDraft != null) {
                                    // A fresh slider owns the displayed recipe. Later moves own only its current draft.
                                    val expected = if (gestureStart == null) dockDocument else stickerSliderDraft.value
                                    if (document !== expected) return@slideDock
                                }
                                slide(next)
                                stickerSliderDraft?.value = document
                            },
                            onSlideFinished = finishDockSlide@{
                                if (!ownsDockSlide()) return@finishDockSlide
                                if (stickerSliderDraft != null &&
                                    (gestureStart == null || document !== stickerSliderDraft.value)) return@finishDockSlide
                                finishSlide()
                                stickerSliderDraft?.value = null
                            },
                            ownsCaptionNumericGesture = { entry, draft ->
                                val ownsTarget = dockTab == EditTab.TEXT && ownsDockWorkspace() &&
                                    creativeTools.textIndex == captionSelection
                                ownsTarget && if (draft == null) {
                                    gestureStart == null && !liveGesture && document === entry
                                } else {
                                    gestureStart === entry && liveGesture && document === draft
                                }
                            },
                            onDevelopControlTargetChange = {
                                val current = (anchorsDevelopControl || dockTab == EditTab.CROP) &&
                                    collageCropMount?.value != false && ownsDockWorkspace()
                                if (current) cancelDraft()
                                current
                            },
                            ownsDevelopReset = if (onDoneCollagePhoto != null) ::ownsDockTarget else null,
                            onMixerTarget = if (retainsDockTargets) {
                                { target: MixerTarget -> dockMixerTarget = target }
                            } else null,
                            onDevelopTarget = if (retainsDockTargets) {
                                { target: DevelopDockTarget -> dockDevelopTarget = target }
                            } else null,
                            onFrameControl = if (retainsDockTargets && dockTab == EditTab.FRAMES) {
                                { target: RegularFrameControl -> dockFrameControl = target }
                            } else null,
                            onCropAdjustment = if (retainsDockTargets && dockTab == EditTab.CROP) {
                                { target: CropAdjustment ->
                                    dockCropAdjustment = target.takeUnless { it == CropAdjustment.STRAIGHTEN }
                                }
                            } else null,
                            onSelectLook = selectLook@{ key, grade ->
                                if (key.startsWith("saved-") && !SavedLooks.isCurrent(displayedLookLibrary.revision)) {
                                    notice = "Saved looks changed. Select the look again."
                                    return@selectLook
                                }
                                if (onDoneCollagePhoto == null || ownsDockTarget()) applyLook(key, grade)
                            },
                            onAutoTone = { isMounted ->
                                dockSource?.let { autoAdjust(EditTab.LIGHT, dockOwner, dockRevision, it, dockDocument, isMounted) }
                            },
                            onAutoWB = { isMounted ->
                                dockSource?.let { autoAdjust(EditTab.COLOR, dockOwner, dockRevision, it, dockDocument, isMounted) }
                            },
                            onSaveLook = ::saveLook,
                            onSavedLooksChanged = { savedLookLibrary = SavedLooks.snapshot(context) },
                            onSaveProject = { saveProject() },
                            onProjects = ::openProjects,
                            onOpen = ::openPicker,
                            onCollage = { chooseWorkspace(WorkspaceMode.COLLAGE) },
                            onCreativeTool = { selected ->
                                if (cancelDraft()) stickerSliderDraft?.value = null
                                if (creativeTools.selectedSticker(document)?.id != selected.selectedSticker(document)?.id) {
                                    stickerSelectionGeneration += 1
                                }
                                creativeTools = selected
                            },
                            onNewText = { editWords(true) },
                            onEditText = { editWords(false) },
                            onParagraphAlignment = align@{ index, alignment ->
                                if (photoOwnerId != dockOwner || contentRevision != dockRevision ||
                                    document !== dockDocument || creativeTools.textIndex != captionSelection ||
                                    selectedTab != EditTab.TEXT || paragraphToolGeneration != captionTool ||
                                    gestureEpoch != dockGesture || !photoToolsExpanded || !chromeVisible ||
                                    original == null || precisionSource != null || workspaceNavigation.current != WorkspaceMode.PHOTO ||
                                    busy || exporting || gestureStart != null || liveGesture || painting ||
                                    pendingDeparture != null || switchRequest != null || optionsExpanded ||
                                    showTextDialog || showSaveProject || showSaveLook || showProjects ||
                                    tileExit != null || showRegularExit || showCatalog || showPhotoReset ||
                                    showPhotoDelete || showPhotoHelp || photoCollision != null || photoRetryIntent != null ||
                                    photoExport.dialogVisible || photoExport.recoveryVisible) return@align
                                val captions = document.creative.text
                                if (captions.isEmpty() || index != captionSelection.coerceIn(0, captions.lastIndex)) return@align
                                val caption = captions[index]
                                val paragraph = caption.paragraph ?: return@align
                                if (caption.arc != null || paragraph.verticalAlignment == alignment) return@align
                                val updated = captions.toMutableList()
                                updated[index] = caption.copy(paragraph = paragraph.copy(verticalAlignment = alignment))
                                if (commit(document.copy(creative = document.creative.copy(text = updated)))) {
                                    activeLook = "custom"
                                }
                            },
                            onAddSticker = ::openStickerBrowser,
                            onHistogram = {},
                            onCommitAndSelect = commitAndSelect@{ next, selected ->
                                // A current Text command can cancel the held drag through commit().
                                // A command captured before a newer draft still fails exact ownership.
                                if (dockTab == EditTab.TEXT && (!ownsDockTarget() ||
                                        paragraphToolGeneration != captionTool ||
                                        creativeTools.textIndex != captionSelection)) return@commitAndSelect
                                if (dockTab == EditTab.SHAPES || dockTab == EditTab.STICKERS) {
                                    if (photoOwnerId != dockOwner || contentRevision != dockRevision ||
                                        document !== dockDocument || selectedTab != dockTab) return@commitAndSelect
                                    if (dockTab == EditTab.SHAPES && creativeTools.shapeIndex != shapeSelection) {
                                        return@commitAndSelect
                                    }
                                    if (dockTab == EditTab.STICKERS &&
                                        (stickerSelectionGeneration != dockStickerSelection ||
                                            creativeTools.selectedSticker(document)?.id != dockStickerId ||
                                            !photoToolsExpanded || !chromeVisible ||
                                            workspaceNavigation.current != WorkspaceMode.PHOTO || busy || exporting ||
                                            gestureStart != null || pendingDeparture != null || switchRequest != null ||
                                            optionsExpanded || stickerPickerToken != null || showCatalog || tileExit != null ||
                                            showSaveLook || showSaveProject || showProjects || photoRetryIntent != null ||
                                            photoCollision != null || photoExport.dialogVisible || photoExport.recoveryVisible)
                                    ) return@commitAndSelect
                                }
                                if (commit(next)) {
                                    activeLook = "custom"
                                    creativeTools = selected
                                }
                            }
                        )
                    )
                }
            }
        },
        footer = {
            if (original != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { compare = !compare }, enabled = !busy && !exporting) {
                        Text(if (compare) "Edited" else "Before", color = EditorWhite)
                    }
                    if (zoom > 1.01f) TextButton(onClick = { zoom = 1f; panX = 0f; panY = 0f }) {
                        Text("Fit canvas", color = EditorMint)
                    }
                    if (onDoneCollagePhoto != null) {
                        TextButton(onClick = { if (!busy && !exporting) {
                            cancelDraft(); onCancelCollagePhoto?.invoke()
                        } }, enabled = !busy && !exporting) { Text("Cancel", color = EditorWhite) }
                        captureCollageTileApplyTarget()?.let { target ->
                            key(target.child, target.gestureEpoch, target.uiEpoch) {
                                val action = CollageTileApplyAction.Done(target)
                                TextButton(onClick = { finishCollageTile(action) },
                                    enabled = ownsCollageApplyForeground(null)) {
                                    Text("Done", color = EditorMint)
                                }
                            }
                        }
                    }
                }
            }
            WorkspaceToolsBar(
                expanded = photoToolsExpanded && original != null,
                onOpenTools = { photoToolsExpanded = true },
                onToggleExpanded = {
                    if (photoToolsExpanded && precisionSource != null) cancelDraft()
                    if (selectedTab == EditTab.TEXT) paragraphToolGeneration += 1
                    if (selectedTab == EditTab.DRAW) drawToolGeneration += 1
                    if (selectedTab == EditTab.PRIVACY) privacyToolGeneration += 1
                    photoToolsExpanded = !photoToolsExpanded
                },
                target = if (original == null) "Open a photo to use tools."
                    else if (onDoneCollagePhoto != null) "Selected collage photo" else "Current photo",
                enabled = original != null && !busy && !exporting
            )
        }
    )

    RegularPhotoOverlayLayers(
        editor = {
            if (onDoneCollagePhoto == null) {
                PhotoExportDialogs(photoExport, sourceUri, sourceSize, document, busy, notice,
                    photoOwnerId, catalogIdentity, ordinaryOriginalProof = collageSourceIdentity)
            }
            precisionSourceProfileChoice?.takeIf(::ownsPrecisionSourceProfileChoice)?.let { choice ->
                fun dismissChoice() {
                    if (ownsPrecisionSourceProfileChoice(choice)) cancelDeparture()
                }

                AlertDialog(
                    onDismissRequest = ::dismissChoice,
                    title = { Text("Assign source profile") },
                    text = {
                        val format = if (choice.format == RegularPrecisionFormat.TIFF16) "TIFF" else "PNG"
                        Text("This 16-bit $format has no color profile. Choose the profile that describes its original colors.")
                    },
                    confirmButton = {
                        Row {
                            for (profile in RegularWorkingProfile.entries) {
                                TextButton(onClick = {
                                    if (!busy && !exporting && ownsPrecisionSourceProfileChoice(choice)) {
                                        precisionSourceProfileChoice = null
                                        openPreparedPhoto(PhotoReplacement(choice.uri,
                                            precisionFormat = choice.format,
                                            assignedPrecisionSource = choice.untagged.assign(profile)))
                                    }
                                }, enabled = !busy && !exporting) { Text(profile.label) }
                            }
                        }
                    },
                    dismissButton = { TextButton(onClick = ::dismissChoice) { Text("Cancel") } }
                )
            }
            stickerPickerToken?.let { request ->
                RegularStickerBrowser(
                    onDismiss = { if (stickerPickerToken == request) stickerPickerToken = null },
                    onLibraryProblem = { notice = it }
                ) place@{ artwork ->
                    val input = original ?: return@place false
                    val layers = document.creative.stickers
                    if (stickerPickerToken != request || request.ownerId != photoOwnerId ||
                        request.contentRevision != contentRevision || selectedTab != EditTab.STICKERS ||
                        precisionSource != null || workspaceNavigation.current != WorkspaceMode.PHOTO ||
                        busy || exporting || pendingDeparture != null || layers.size >= StickerOverlay.LIMIT) return@place false
                    val bounds = PhotoGeometryPlan(input.width, input.height, PhotoGeometry.from(document))
                    val edge = minOf(bounds.width, bounds.height) * .24f
                    val longerArtworkEdge = maxOf(artwork.width, artwork.height)
                    val placed = StickerOverlay(UUID.randomUUID(), artwork.ref, artwork.sha256,
                        width = (edge * artwork.width / longerArtworkEdge / bounds.width).coerceAtLeast(StickerOverlay.MIN_SIZE),
                        height = (edge * artwork.height / longerArtworkEdge / bounds.height).coerceAtLeast(StickerOverlay.MIN_SIZE))
                    val next = document.copy(creative = document.creative.copy(stickers = layers + placed))
                    if (!commit(next)) return@place false
                    creativeTools = creativeTools.copy(stickerId = placed.id)
                    activeLook = "custom"
                    stickerPickerToken = null
                    true
                }
            }

            focusMapToken?.takeIf {
                it.ownerId == photoOwnerId && it.contentRevision == contentRevision && pendingDeparture == null
            }?.let { token ->
                (precisionSource as? RegularFocusSource)?.let { source ->
                    val onRevise: ((PreparedFocusStack) -> Boolean)? = if (standaloneRegularRoot() == null) null
                    else adopt@{ stage ->
                        if (focusMapToken != token || photoOwnerId != token.ownerId ||
                            contentRevision != token.contentRevision || precisionSource !== source || busy || exporting ||
                            pendingDeparture != null || switchRequest != null || gestureStart != null ||
                            workspaceNavigation.current != WorkspaceMode.PHOTO) return@adopt false
                        val root = standaloneRegularRoot() ?: return@adopt false
                        val prior = captureNativeWork(NativeWorkMode.REGULAR)
                        val old = prior.regular ?: return@adopt false
                        val revised = stage.revisedRecipe ?: return@adopt false
                        val retained = source.recipe
                        if (prior.id != root.ref.id || old.precision != source.identity ||
                            !RegularFocusDevelop.canAdoptRevision(retained, revised)) return@adopt false
                        val candidate = PhotoReplacement(stage.uri, edits = old.document,
                            precisionFormat = RegularPrecisionFormat.FOCUS_FLOAT, focusStack = stage, reblendPrior = prior)
                        focusMapToken = null
                        pendingDeparture = PhotoDeparture(token, PhotoDepartureKind.REPLACE_PHOTO, replacement = candidate)
                        openPreparedPhoto(candidate)
                        true
                    }
                    key(token.operationId) {
                        RegularFocusMapDialog(source, onAdoptRevision = onRevise) {
                            if (focusMapToken == token) focusMapToken = null
                        }
                    }
                }
            }

            dngPreviewToken?.takeIf {
                it.ownerId == photoOwnerId && it.contentRevision == contentRevision && pendingDeparture == null
            }?.let { token ->
                key(token.operationId) {
                    RegularDngPreviewDialog { if (dngPreviewToken == token) dngPreviewToken = null }
                }
            }

            panoramaPlacementToken?.takeIf { it.ownerId == photoOwnerId && it.contentRevision == contentRevision }?.let { token ->
                (precisionSource as? RegularPanoramaSource)?.let { source ->
                    val onReblend: ((PreparedPanorama) -> Boolean)? = if (standaloneRegularRoot() == null) null
                    else adopt@{ stage ->
                        if (panoramaPlacementToken != token || photoOwnerId != token.ownerId ||
                            contentRevision != token.contentRevision || precisionSource !== source || busy || exporting ||
                            pendingDeparture != null || switchRequest != null || gestureStart != null ||
                            workspaceNavigation.current != WorkspaceMode.PHOTO) return@adopt false
                        val root = standaloneRegularRoot() ?: return@adopt false
                        val prior = captureNativeWork(NativeWorkMode.REGULAR)
                        val old = prior.regular ?: return@adopt false
                        if (prior.id != root.ref.id || old.precision != source.identity ||
                            stage.reblendInputs != source.recipe.inputs) return@adopt false
                        val candidate = PhotoReplacement(stage.uri, edits = old.document,
                            precisionFormat = RegularPrecisionFormat.PANORAMA_FLOAT, panorama = stage, reblendPrior = prior)
                        panoramaPlacementToken = null
                        pendingDeparture = PhotoDeparture(token, PhotoDepartureKind.REPLACE_PHOTO, replacement = candidate)
                        openPreparedPhoto(candidate)
                        true
                    }
                    RegularPanoramaPlacementDialog(source, onReblended = onReblend) { panoramaPlacementToken = null }
                }
            }

            hdrMotionToken?.takeIf {
                it.ownerId == photoOwnerId && it.contentRevision == contentRevision && pendingDeparture == null
            }?.let { token ->
                (precisionSource as? RegularHdrSource)?.let { source ->
                    key(token.operationId) {
                        RegularHdrMotionDialog(source, onCancel = {
                            if (hdrMotionToken == token) hdrMotionToken = null
                        }, onAdopt = adopt@{ stage ->
                            if (hdrMotionToken != token || photoOwnerId != token.ownerId ||
                                contentRevision != token.contentRevision || precisionSource !== source ||
                                busy || exporting || pendingDeparture != null || switchRequest != null ||
                                gestureStart != null || workspaceNavigation.current != WorkspaceMode.PHOTO) return@adopt false
                            val root = standaloneRegularRoot() ?: return@adopt false
                            val prior = captureNativeWork(NativeWorkMode.REGULAR)
                            val old = prior.regular ?: return@adopt false
                            val revised = stage.revisedRecipe ?: return@adopt false
                            val retained = source.recipe
                            if (prior.id != root.ref.id || old.precision != source.identity ||
                                !RegularHdrDevelop.canAdoptRevision(retained, revised)) return@adopt false
                            val candidate = PhotoReplacement(stage.uri, edits = old.document,
                                precisionFormat = RegularPrecisionFormat.HDR_FLOAT, hdrMerge = stage, reblendPrior = prior)
                            hdrMotionToken = null
                            pendingDeparture = PhotoDeparture(token, PhotoDepartureKind.REPLACE_PHOTO, replacement = candidate)
                            openPreparedPhoto(candidate)
                            true
                        })
                    }
                }
            }

            hdrSdrExportToken?.takeIf {
                it.ownerId == photoOwnerId && it.contentRevision == contentRevision && pendingDeparture == null
            }?.let { token ->
                (precisionSource as? RegularHdrLinearSource)?.let { source ->
                    val captured = document
                    key(token.operationId) {
                        RegularHdrSdrExportDialog(source, captured, photoExport.customExportPixelLimit, onDismiss = {
                            if (hdrSdrExportToken == token) hdrSdrExportToken = null
                        }) { whitePoint, outputSpace, outputFormat, sizedSettings, nativeRights ->
                            if (hdrSdrExportToken == token && token.ownerId == photoOwnerId &&
                                token.contentRevision == contentRevision && document == captured &&
                                precisionSource === source && !busy && !exporting && pendingDeparture == null &&
                                switchRequest == null && gestureStart == null) {
                                hdrSdrExportToken = null
                                photoExport.requestHdrSdr(
                                    sourceUri, source.identity, captured, token.ownerId, whitePoint, source.format,
                                    outputSpace, outputFormat, sizedSettings, nativeRights
                                )
                            }
                        }
                    }
                }
            }
            hdrPqExportToken?.takeIf {
                it.ownerId == photoOwnerId && it.contentRevision == contentRevision && pendingDeparture == null
            }?.let { token ->
                (precisionSource as? RegularHdrLinearSource)?.let { source ->
                    key(token.operationId) {
                        val captured = document
                        var resizeRequest by remember { mutableStateOf<Any?>(null) }
                        val activeResize = resizeRequest
                        val dismiss: () -> Unit = { if (hdrPqExportToken == token) hdrPqExportToken = null }
                        fun submit(settings: ExportSettings? = null, rights: RegularJpegRights? = null) {
                            if (hdrPqExportToken == token && token.ownerId == photoOwnerId &&
                                token.contentRevision == contentRevision && document == captured &&
                                precisionSource === source && !busy && !exporting && pendingDeparture == null &&
                                switchRequest == null && gestureStart == null) {
                                hdrPqExportToken = null
                                photoExport.requestHdrPqPng(
                                    sourceUri, source.identity, captured, token.ownerId, source.format, settings, rights
                                )
                            }
                        }

                        if (activeResize != null) {
                            key(activeResize) {
                                RegularSizedNativeExportDialog(
                                    initialColorSpace = PrecisionTiff16.ColorSpace.SRGB,
                                    customPixelLimit = photoExport.customExportPixelLimit,
                                    onClose = { if (resizeRequest === activeResize) resizeRequest = null },
                                    fixedFormat = ImageExportFormat.PNG,
                                    allowProfileChoice = false,
                                    limitToStandardDimensions = true
                                ) { settings, _, rights, _ ->
                                    if (resizeRequest === activeResize) submit(settings, rights)
                                }
                            }
                        } else {
                            AlertDialog(
                                onDismissRequest = dismiss,
                                title = { Text("Export HDR PQ PNG") },
                                text = {
                                    val units = if (source is RegularHdrSource) "scene-linear 1" else "linear-light 1"
                                    val preview = if (hdrPreviewRequested) "" else " The editor preview remains SDR."
                                    Text("16-bit Rec.2020 PQ for HDR viewers. Reference white: $HDR_PQ_REFERENCE_WHITE nits " +
                                        "at $units after exposure. Peak: $HDR_PQ_PEAK nits. Brighter components are clipped.$preview")
                                },
                                confirmButton = {
                                    TextButton(onClick = { if (resizeRequest == null) submit() },
                                        modifier = Modifier.testTag("regular-hdr-pq-export")) { Text("Export HDR PNG") }
                                },
                                dismissButton = {
                                    Row {
                                        TextButton(onClick = dismiss) { Text("Cancel") }
                                        TextButton(onClick = {
                                            if (hdrPqExportToken == token && resizeRequest == null) resizeRequest = Any()
                                        }, modifier = Modifier.testTag("regular-hdr-pq-resize")) { Text("Resize output…") }
                                    }
                                }
                            )
                        }
                    }
                }
            }
            sizedPrecisionExportToken?.let { token ->
                val precision = precisionSource
                val uri = sourceUri
                val outputSpace = precision?.sizedExportProfile(document)
                if (precision != null && uri != null && outputSpace != null) {
                    RegularSizedNativeExportDialog(
                        initialColorSpace = outputSpace,
                        customPixelLimit = photoExport.customExportPixelLimit,
                        onClose = { if (sizedPrecisionExportToken == token) sizedPrecisionExportToken = null },
                        allowSharpening = true
                    ) { settings, colorSpace, nativeRights, sharpenOutput ->
                        if (sizedPrecisionExportToken == token) {
                            sizedPrecisionExportToken = null
                            if (!busy && !exporting && gestureStart == null && pendingDeparture == null &&
                                switchRequest == null && token.ownerId == photoOwnerId &&
                                token.contentRevision == contentRevision && sourceUri == uri &&
                                precisionSource?.identity == precision.identity) {
                                photoExport.requestSizedPrecision(uri, precision.identity, document,
                                    photoOwnerId, precision.format, settings, colorSpace,
                                    protectCatalogOriginal = protectCurrentCatalogPrecision(),
                                    layeredPrecisionParent = currentLayeredExportParent(), nativeRights = nativeRights,
                                    sharpenOutput = sharpenOutput)
                            }
                        }
                    }
                }
            }
            tiffExportToken?.let { token ->
                val inputProfile = precisionSource?.inputWorkingProfile()
                val selected = inputProfile?.let(document.precisionProfile::working)
                    ?.takeIf { !document.precisionProfile.isNeutral }
                Tiff16ExportDialog(onDismiss = { tiffExportToken = null }, workingProfile = selected, onProfile = { colorSpace, sharpenOutput ->
                    if (tiffExportToken == token) {
                        tiffExportToken = null
                        val precision = precisionSource
                        if (!busy && !exporting && token.ownerId == photoOwnerId && token.contentRevision == contentRevision &&
                            precision != null && precision !is RegularHdrLinearSource && sourceUri != null && !cancelDraft()) {
                            photoExport.requestPrecision(sourceUri, precision.identity, document,
                                photoOwnerId, precision.format, colorSpace, sharpenTiffOutput = sharpenOutput,
                                protectCatalogOriginal = protectCurrentCatalogPrecision(),
                                layeredPrecisionParent = currentLayeredExportParent())
                        }
                    }
                })
            }
            if (showPhotoHelp) PhotoHelpDialog { showPhotoHelp = false }
            if (showPhotoDelete) WorkspaceDeleteDialog(
                message = "Clear the current photo and its editing history?",
                onConfirm = {
                    if (!busy && !exporting && sourceUri != null) {
                        val owner = photoOwnerId
                        val standalone = standaloneRegularRoot(owner)
                        if (standalone != null) {
                            val revision = contentRevision
                            closeStandaloneRegular(standalone, delete = true,
                                stillOwned = { showPhotoDelete && photoOwnerId == owner && contentRevision == revision },
                                onFailure = { photoDeleteError = nativeWorkMessage(it) })
                        } else if (nativeActive?.state?.regular?.ownerId == owner) {
                            operationBusy = true
                            scope.launch {
                                try {
                                    if (revokeWorkingOwner(owner)) closeCurrentPhoto(recoveryResolved = true)
                                    else photoDeleteError = "Could not clear the working session. Current work is still open."
                                } finally { operationBusy = false }
                            }
                        } else if (photoExport.resolveNativeDraft(owner)) closeCurrentPhoto(recoveryResolved = true)
                        else photoDeleteError = "Could not clear this photo's recovery record. Current work is still open."
                    }
                },
                onCancel = { showPhotoDelete = false; photoDeleteError = null },
                busy = busy || exporting,
                error = photoDeleteError
            )
            if (showPhotoReset) AlertDialog(
                onDismissRequest = { showPhotoReset = false },
                title = { Text("Reset all edits?") },
                text = { Text("Reset edits on the current photo input. The input stays available and you can undo the reset.") },
                confirmButton = { TextButton(onClick = {
                    commit(EditDocument()); activeLook = "none"; showPhotoReset = false
                }) { Text("Reset") } },
                dismissButton = { TextButton(onClick = { showPhotoReset = false }) { Text("Cancel") } }
            )
            inkTransform?.let { request ->
                key(request) {
                    val strokes = request.document.creative.strokes
                    // A legacy erase record clears earlier pixels, so keep its place in the drawing.
                    fun canMove(offset: Int) = strokes.getOrNull(request.index + offset)?.erase == false
                    RegularInkTransformDialog(
                        canSendBackward = canMove(-1),
                        canBringForward = canMove(1),
                        onDismiss = { if (inkTransform === request) inkTransform = null },
                        onApply = applyTransform@{ size, rotation, orderOffset, mirrorHorizontally, mirrorVertically ->
                            if (inkTransform !== request || document !== request.document ||
                                photoOwnerId != request.owner || contentRevision != request.revision ||
                                selectedTab != EditTab.DRAW || !creativeTools.transformInk || busy || exporting || compare) {
                                return@applyTransform "The drawing changed. Select the stroke again."
                            }
                            if (orderOffset !in -1..1 || (orderOffset != 0 && !canMove(orderOffset))) {
                                return@applyTransform "This stroke cannot move farther in that direction."
                            }
                            val updated = InkMath.transform(
                                strokes[request.index], size, rotation, request.aspect,
                                mirrorHorizontally = mirrorHorizontally, mirrorVertically = mirrorVertically
                            )
                                ?: return@applyTransform "Keep the stroke and brush size within the photo’s limits."
                            val next = strokes.toMutableList().apply {
                                removeAt(request.index)
                                add(request.index + orderOffset, updated)
                            }
                            if (!commit(document.copy(creative = document.creative.withStrokes(next,
                                    movedIndex = request.index.takeIf { orderOffset != 0 })))) {
                                return@applyTransform "Could not apply the stroke transform. Try again."
                            }
                            inkTransform = null
                            null
                        }
                    )
                }
            }
            if (showTextDialog) {
                TextEditDialog(
                    content = textDraft,
                    onContent = { textDraft = it },
                    onSave = ::saveWords,
                    onDismiss = { showTextDialog = false }
                )
            }
            if (showSaveLook) lookSaveToken?.let { token ->
                val name = draftName
                val target = lookSaveTarget
                if (target == null) {
                    SaveNameDialog(
                        title = "Save my look",
                        description = "Save your color and curve settings for other photos. " +
                            "Your original remains unchanged.",
                        name = name,
                        onName = {
                            if (lookSaveToken === token && !writingLook) {
                                draftName = it
                                lookSaveError = null
                            }
                        },
                        onSave = { publishLook(token, name, null) },
                        onDismiss = { if (lookSaveToken === token && !writingLook) closeLookSave() },
                        error = lookSaveError,
                        enabled = !writingLook,
                        validateName = {
                            if (it.length > SavedLooks.NAME_LIMIT) "Use a name up to ${SavedLooks.NAME_LIMIT} characters long."
                            else null
                        }
                    )
                } else {
                    fun cancelReplace() {
                        if (lookSaveToken === token && lookSaveTarget === target && !writingLook) lookSaveTarget = null
                    }
                    AlertDialog(
                        onDismissRequest = ::cancelReplace,
                        title = { Text("Replace saved look?") },
                        text = { Text("Replace “${target.name}” with this photo’s current color and curve settings?") },
                        confirmButton = {
                            TextButton(onClick = { publishLook(token, name, target) }, enabled = !writingLook) {
                                Text("Replace look")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = ::cancelReplace, enabled = !writingLook) { Text("Cancel") }
                        }
                    )
                }
            }
        },
        projects = {
            if (showSaveProject && photoCollision == null) {
                SaveNameDialog(
                    title = if (onDoneCollagePhoto != null) "Save photo project" else "Save editable project",
                    description = "Stores your edits and a local reference to this photo. Keep the original photo available.",
                    name = draftName,
                    onName = { draftName = it; projectSaveError = null },
                    error = projectSaveError,
                    onSave = {
                        val target = activePhotoProject
                        performPhotoSave(if (!photoSaveAs && target != null)
                            ProjectSaveIntent.Update(target) else ProjectSaveIntent.Create(draftName))
                    },
                    onDismiss = ::cancelDeparture
                )
            }
            photoRetryIntent?.let { retry ->
                val reason = photoSaveRecoveryReason
                val canRetry = reason == ProjectSaveFailure.STORAGE_FAILURE
                val canSaveAs = canRetry || reason == ProjectSaveFailure.TARGET_CHANGED
                fun ownsRecovery() = photoRetryIntent === retry && photoSaveRecoveryReason == reason
                fun dismissRecovery() { if (ownsRecovery()) cancelDeparture() }
                AlertDialog(
                    onDismissRequest = ::dismissRecovery,
                    title = { Text("Project was not saved") },
                    text = { Text(projectSaveError ?: "Your working edits remain open.") },
                    confirmButton = {
                        if (canSaveAs) Column {
                            if (canRetry) TextButton(onClick = {
                                if (ownsRecovery()) performPhotoSave(retry)
                            }, enabled = !busy) { Text("Retry") }
                            TextButton(onClick = {
                                if (ownsRecovery()) {
                                    photoRetryIntent = null
                                    photoSaveRecoveryReason = null
                                    photoSaveAs = true
                                    draftName = ""
                                    projectSaveError = null
                                    showSaveProject = true
                                }
                            }, enabled = !busy) { Text("Save as…") }
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = ::dismissRecovery) {
                            Text(if (canSaveAs) "Cancel" else "Return to editing")
                        }
                    },
                )
            }
            photoCollision?.let { collision ->
                AlertDialog(
                    onDismissRequest = ::cancelDeparture,
                    title = { Text("Replace saved project?") },
                    text = { Text("Replace “" + collision.name + "” with this photo project? Its original media stays unchanged.") },
                    confirmButton = { TextButton(onClick = {
                        photoCollision = null
                        performPhotoSave(ProjectSaveIntent.Replace(collision))
                    }, enabled = !busy) { Text("Replace") } },
                    dismissButton = { TextButton(onClick = ::cancelDeparture) { Text("Cancel") } }
                )
            }
            if (showProjects) {
                ProjectsDialog(
                    projects = savedProjects,
                    selectedProject = selectedProject,
                    enabled = !busy,
                    onSelect = { if (!busy) selectedProject = it },
                    onOpen = {
                        val expected = selectedProject
                        val captured = pendingDeparture
                        val readable = savedProjects.any { it.project == expected && it.readable }
                        if (expected != null && readable && captured != null && departureOwned(captured) && !busy) {
                            operationBusy = true
                            scope.launch {
                                val loaded = withContext(Dispatchers.IO) { ProjectStore.loadNamed(context, expected) }
                                operationBusy = false
                                if (pendingDeparture != captured || !departureOwned(captured) ||
                                    selectedProject != expected) return@launch
                                if (loaded == null) {
                                    cancelDeparture()
                                    notice = "Could not open that project. Your photo is unchanged."
                                } else {
                                    val manifest = loaded.content.linkedWork
                                    if (manifest == null) {
                                        showProjects = false
                                        openPreparedPhoto(PhotoReplacement(loaded.content.image, loaded.content.document,
                                            loaded.project.name, loaded.project,
                                            ordinaryOriginalProof = loaded.content.ordinaryOriginalProof))
                                    } else {
                                        var staged: PreparedNamedWorkspace? = null
                                        var adopted = false
                                        operationBusy = true
                                        try {
                                            staged = prepareNamedWorkspace(
                                                manifest, loaded.project, regularDeparture = captured
                                            ) { state ->
                                                val candidate = findCatalogNamedOriginal(
                                                    state, captured, loaded.project, manifest
                                                )
                                                if (candidate != null && pendingDeparture == captured &&
                                                    departureOwned(captured) && selectedProject == expected &&
                                                    workspaceNavigation.current == WorkspaceMode.PHOTO) {
                                                    catalogNamedOriginal = candidate
                                                    nativeOpenError = null
                                                    showProjects = false
                                                }
                                            }
                                            if (staged != null) {
                                                val openedRegular = if (onDoneCollagePhoto == null &&
                                                    isStandaloneRegular(staged.work.state)
                                                ) NativeRegularNamedOpen(staged.ref, manifest) else null
                                                if (publishPreparedWork(staged.work, staged.photo, NativeWorkMode.REGULAR,
                                                        stillOwned = {
                                                            pendingDeparture == captured && departureOwned(captured) &&
                                                                (openedRegular == null || selectedProject == expected &&
                                                                    workspaceNavigation.current == WorkspaceMode.PHOTO)
                                                        },
                                                        openedRegular = openedRegular)) {
                                                    adopted = true
                                                    cancelDeparture()
                                                }
                                            }
                                        } finally {
                                            if (!adopted) staged?.photo?.discard()
                                            try {
                                                withContext(NonCancellable) {
                                                    staged?.let { nativeStore.release(it.work) }
                                                }
                                            } finally {
                                                operationBusy = false
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    },
                    onDelete = {
                        val expected = selectedProject
                        val captured = pendingDeparture
                        if (expected != null && captured != null && departureOwned(captured) && !busy) {
                            projectDeleteRef = expected
                            showProjects = false
                        }
                    },
                    onDismiss = ::cancelDeparture,
                    workingDrafts = if (onDoneCollagePhoto == null) workingDrafts(NativeWorkMode.REGULAR) else emptyList(),
                    onOpenWorkingDraft = { id ->
                        pendingDeparture?.takeIf { departureOwned(it) }?.let {
                            openWorkingDraft(id, NativeWorkMode.REGULAR, it)
                        }
                    }
                )
            }
            projectDeleteRef?.let { expected ->
                val closeConfirmation = {
                    if (!busy) {
                        projectDeleteRef = null
                        showProjects = true
                    }
                }
                AlertDialog(
                    onDismissRequest = closeConfirmation,
                    title = { Text("Delete saved project?") },
                    text = { Text("Delete “" + expected.name + "” from saved projects. Your original photo stays on your phone.") },
                    confirmButton = {
                        TextButton(onClick = {
                            val pending = pendingDeparture
                            if (!busy && projectDeleteRef == expected && pending != null && departureOwned(pending)) {
                                val deleteEpoch = photoUiEpoch
                                operationBusy = true
                                scope.launch {
                                    val (deleted, refreshed) = withContext(Dispatchers.IO) {
                                        val result = ProjectStore.deleteNamed(context, expected)
                                        result to ProjectStore.listMetadata(context)
                                    }
                                    operationBusy = false
                                    if (deleted && activePhotoProject?.id == expected.id) activePhotoProject = null
                                    if (photoUiEpoch != deleteEpoch || pendingDeparture != pending ||
                                        !departureOwned(pending)) return@launch
                                    projectDeleteRef = null
                                    if (refreshed == null) {
                                        cancelDeparture()
                                        notice = if (deleted) "Project reference removed. Could not refresh saved projects."
                                            else "Could not read saved projects. Your photo is unchanged."
                                    } else {
                                        savedProjects = refreshed
                                        selectedProject = null
                                        showProjects = true
                                        notice = if (deleted) "Project reference removed."
                                            else "The saved project changed or could not be deleted."
                                    }
                                }
                            }
                        }, enabled = !busy) { Text("Delete saved project") }
                    },
                    dismissButton = {
                        TextButton(onClick = closeConfirmation, enabled = !busy) { Text("Cancel") }
                    }
                )
            }
        },
        departure = {
            if (showRegularExit) WorkspaceDepartureDialog(
                message = "Save this photo project, discard the unsaved changes, or cancel.",
                onSave = { showRegularExit = false; saveProject() },
                onDiscard = {
                    pendingDeparture = pendingDeparture?.copy(discard = true)
                    continueDeparture()
                },
                onCancel = ::cancelDeparture
            )
            tileExit?.let { exit ->
                key(exit) {
                    val keep = onKeepCollageChildDraft.takeIf { exit.workspace == null }
                    val keepReady = keep != null && canKeepCollageChildDraft(exit.target.child)
                    WorkspaceDepartureDialog(
                        title = "Apply tile changes?",
                        message = when {
                            exit.workspace != null ->
                                "Resolve this tile first. The collage will remain open until its own departure is resolved."
                            keep != null && !keepReady ->
                                "Keep will be available after the latest tile edits are retained. You can also apply or discard the changes."
                            keep != null -> "Apply the changes, keep a draft, or discard the changes and return to the collage."
                            else -> "Apply the changes to this tile or discard them and return to the collage."
                        },
                        saveLabel = "Apply to tile",
                        discardLabel = "Discard tile changes",
                        onSave = { finishCollageTile(exit) },
                        onDiscard = {
                            if (tileExit === exit && !busy && !exporting) {
                                tileExit = null
                                val mode = exit.workspace
                                if (mode == null) onCancelCollagePhoto?.invoke()
                                else onRequestCollageWorkspace?.invoke(mode, null)
                            }
                        },
                        onCancel = { if (tileExit === exit) tileExit = null },
                        keepDraftLabel = "Keep tile draft",
                        keepDraftEnabled = keepReady,
                        onKeepDraft = keep?.let { retain ->
                            {
                                if (ownsCollageApplyForeground(exit) && ownsCollageApplyTarget(exit.target) &&
                                    !cancelDraft() && retain(exit.target.child)) tileExit = null
                            }
                        }
                    )
                }
            }
        }
    )
}

@Composable
private fun RegularExactOriginalDialog(
    request: Any,
    pickerAttempt: Any?,
    busy: Boolean,
    title: String,
    mimeTypes: Array<String>,
    message: String,
    ownsRequest: () -> Boolean,
    onChoose: () -> Unit,
    onResult: (Any, Uri?) -> Unit,
    onDismiss: () -> Unit,
    canChoose: Boolean = true,
    beforeLaunch: suspend (Any) -> Boolean = { true }
) {
    val ownsDialog = ownsRequest()
    LaunchedEffect(request, ownsDialog, busy) {
        if (!ownsDialog && !busy) onDismiss()
    }
    key(request) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(title) },
            text = { Text(if (busy) "Verifying the original…" else message) },
            confirmButton = {
                TextButton(onClick = onChoose, enabled = canChoose && !busy && pickerAttempt == null) {
                    Text("Choose exact original")
                }
            },
            dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") } }
        )
        if (pickerAttempt != null) key(pickerAttempt) {
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                onResult(pickerAttempt, uri)
            }
            LaunchedEffect(pickerAttempt) {
                if (beforeLaunch(pickerAttempt)) picker.launch(mimeTypes)
            }
        }
    }
}
