package com.greenezone.gzphotoeditor.ui

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import androidx.activity.result.ActivityResult
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditDocumentCodec
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportDocumentIdentity
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportPixelSize
import com.greenezone.gzphotoeditor.editor.ExportSizing
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.GeometryMath
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.ImageExportWriter
import com.greenezone.gzphotoeditor.editor.ImagePipeline
import com.greenezone.gzphotoeditor.editor.NativeWorkCodec
import com.greenezone.gzphotoeditor.editor.NativeWorkFiles
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeRevisionRef
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProMaskSource
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.RegularPortablePhotoFile
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PhotoGeometry
import com.greenezone.gzphotoeditor.editor.PhotoGeometryPlan
import com.greenezone.gzphotoeditor.editor.RegularCatalogSourceBytes
import com.greenezone.gzphotoeditor.editor.RegularDevelopSource
import com.greenezone.gzphotoeditor.editor.RegularDetailEdits
import com.greenezone.gzphotoeditor.editor.RegularLensEdits
import com.greenezone.gzphotoeditor.editor.RegularLensProfile
import com.greenezone.gzphotoeditor.editor.RegularPerspectiveEdits
import com.greenezone.gzphotoeditor.editor.RegularProfileEdits
import com.greenezone.gzphotoeditor.editor.RegularWhiteBalanceEdits
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import com.greenezone.gzphotoeditor.editor.supportsRawSizedDelivery
import com.greenezone.gzphotoeditor.editor.supportsWorkingProfile
import com.greenezone.gzphotoeditor.editor.RegularCatalogXmp
import com.greenezone.gzphotoeditor.editor.RegularJpegMetadata
import com.greenezone.gzphotoeditor.editor.RegularJpegRights
import com.greenezone.gzphotoeditor.editor.supportsPrecisionRecipe
import com.greenezone.gzphotoeditor.editor.writeDevelopedDisplayP3Png
import com.greenezone.gzphotoeditor.editor.writeDevelopedPng
import com.greenezone.gzphotoeditor.editor.writeDevelopedTiff
import com.greenezone.gzphotoeditor.editor.hdrSdrJpegSettings
import com.greenezone.gzphotoeditor.editor.writeToneMappedSdrJpeg
import com.greenezone.gzphotoeditor.editor.writeToneMappedSdrPng
import com.greenezone.gzphotoeditor.editor.writeToneMappedSdrTiff
import com.greenezone.gzphotoeditor.editor.writeHdrPqPng
import com.greenezone.gzphotoeditor.editor.RegularHdrLinearSource
import com.greenezone.gzphotoeditor.editor.RegularHdrSource
import com.greenezone.gzphotoeditor.editor.isHdrLinear
import com.greenezone.gzphotoeditor.editor.RegularHdrWhitePoint
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionChannelCurvesEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionColorMixerEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionCurveEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSaturationEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.RegularPrecisionToneEdits
import com.greenezone.gzphotoeditor.editor.RegularRawCameraCapability
import com.greenezone.gzphotoeditor.editor.RegularTiffSource
import com.greenezone.gzphotoeditor.editor.SocialPreset
import com.greenezone.gzphotoeditor.editor.inspectExportDocument
import com.greenezone.gzphotoeditor.editor.nativeDeliverySize
import com.greenezone.gzphotoeditor.editor.regularExportFileKey
import com.greenezone.gzphotoeditor.editor.writeSizedHdrPqPng
import com.greenezone.gzphotoeditor.editor.writeSizedNativeDelivery
import com.greenezone.gzphotoeditor.editor.writeSizedToneMappedSdr
import com.greenezone.gzphotoeditor.editor.writeStagedImage
import com.greenezone.gzphotoeditor.editor.regularStickerBitmaps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

private const val CATALOG_SOURCE_SCHEMA = "verified-catalog-source-v1"
private const val JPEG_METADATA_SCHEMA = "regular-jpeg-metadata-v1"
private const val PRECISION_SCHEMA = "srgb-png16-v1"
private const val PROTECTED_CATALOG_PRECISION_FIELD = "protectCatalogOriginal"
private const val LAYERED_PRECISION_PARENT_FIELD = "layeredPrecisionParent"
private const val CALIBRATED_VIGNETTE_FIELD = "calibratedVignette"
private const val CALIBRATED_FRINGE_FIELD = "calibratedFringe"
private const val CALIBRATED_DISTORTION_FIELD = "calibratedDistortion"
private const val PRECISION_ASSIGNMENT_FIELD = "sourceAssignment"
private const val PRECISION_ASSIGNMENT_VERSION = 1
private const val DISPLAY_P3_PNG_SCHEMA = "display-p3-png16-v1"
private const val DISPLAY_P3_SHARPENED_PNG_SCHEMA = "display-p3-png16-sharpen-v1"
private const val DNG_PRECISION_SCHEMA = "calibrated-dng-to-srgb-png16-v1"
private const val NIKON_D1H_NEF_SCHEMA = "nikon-d1h-nef-to-srgb-png16-v1"
private const val NIKON_D2H_NEF_SCHEMA = "nikon-d2h-nef-to-srgb-png16-v1"
private const val CANON_350D_CR2_SCHEMA = "canon-350d-cr2-to-srgb-png16-v1"
private const val CANON_450D_CR2_SCHEMA = "canon-450d-cr2-to-srgb-png16-v1"
private const val CANON_400D_CR2_SCHEMA = "canon-400d-cr2-to-srgb-png16-v1"
private const val CANON_40D_CR2_SCHEMA = "canon-40d-cr2-to-srgb-png16-v1"
private const val CANON_30D_CR2_SCHEMA = "canon-30d-cr2-to-srgb-png16-v1"
private const val CANON_1000D_CR2_SCHEMA = "canon-1000d-cr2-to-srgb-png16-v1"
private const val CANON_500D_CR2_SCHEMA = "canon-500d-cr2-to-srgb-png16-v1"
private const val CANON_20D_CR2_SCHEMA = "canon-20d-cr2-to-srgb-png16-v1"
private const val SONY_A7S_III_ARW_SCHEMA = "sony-a7s-iii-arw-to-srgb-png16-v1"
private const val TIFF_PRECISION_SCHEMA = "managed-tiff16-v1"
private const val TIFF_SHARPENED_SCHEMA = "managed-tiff16-sharpen-v1"
private const val OUTPUT_SHARPENING_FIELD = "outputSharpening"
private const val SDR_PNG_OUTPUT_FIELD = "sdrPngOutputSharpening"
private const val SDR_TIFF_OUTPUT_FIELD = "sdrTiffOutputSharpening"
private const val LINEAR_LUMA_SHARPENING = "linear-luma-v1"
private const val TIFF_TO_PNG_SCHEMA = "icc-tiff16-to-srgb-png16-v1"
private const val FOCUS_TO_PNG_SCHEMA = "focus-stack-to-srgb-png16-v1"
private const val PANORAMA_TO_PNG_SCHEMA = "planar-panorama-to-srgb-rgba16-v1"
private const val HDR_SDR_TIFF_SCHEMA = "hdr-reinhard-sdr-tiff16-v1"
private const val HDR_SDR_JPEG_SCHEMA = "hdr-reinhard-sdr-srgb-jpeg8-v1"
private const val HDR_SDR_PNG_SCHEMA = "hdr-reinhard-sdr-srgb-png16-v1"
private const val HDR_SDR_P3_PNG_SCHEMA = "hdr-reinhard-sdr-display-p3-png16-v1"
private const val HDR_PQ_PNG_SCHEMA = "hdr-rec2020-pq-png16-v1"
private const val PQ_IMPORT_SDR_PNG_SCHEMA = "pq-png16-to-reinhard-sdr-srgb-png16-v1"
private const val PQ_IMPORT_SDR_P3_PNG_SCHEMA = "pq-png16-to-reinhard-sdr-display-p3-png16-v1"
private const val PQ_IMPORT_PQ_PNG_SCHEMA = "pq-png16-to-rec2020-pq-png16-v1"
private const val SIZED_PRECISION_FIELD = "sizedPrecisionVersion"
private const val NATIVE_RIGHTS_FIELD = "nativeRights"
private const val NATIVE_RIGHTS_VERSION = 1
private val precisionExportSettings = ExportSettings(
    format = ImageExportFormat.PNG,
    background = ExportBackground.TRANSPARENT
)

private fun canSharpenOrdinaryOutput(source: Uri?): Boolean =
    source != null && source.scheme == "content" && !source.authority.isNullOrEmpty()

internal data class PhotoExportRequest(
    val source: Uri,
    val settings: ExportSettings,
    val edits: EditDocument,
    val precision: RegularPrecisionSource.Identity? = null,
    val precisionFormat: RegularPrecisionFormat = RegularPrecisionFormat.PNG16,
    val tiffColorSpace: PrecisionTiff16.ColorSpace? = null,
    val catalogIdentity: CatalogMediaIdentity? = null,
    val jpegMetadata: RegularJpegMetadata.Selection? = null,
    val hdrWhitePoint: RegularHdrWhitePoint? = null,
    val sharpenTiffOutput: Boolean = false,
    val sharpenPngOutput: Boolean = false,
    val hdrPqOutput: Boolean = false,
    val displayP3Png: Boolean = false,
    val protectCatalogOriginal: Boolean = false,
    val hdrSdrColorSpace: PrecisionTiff16.ColorSpace = PrecisionTiff16.ColorSpace.SRGB,
    val sharpenSdrPng: Boolean = false,
    val sizedPrecision: Boolean = false,
    val layeredPrecisionParent: NativeRevisionRef? = null,
    val nativeRights: RegularJpegRights? = null,
    val sharpenSdrTiff: ProMaskSourceRef? = null
) {
    val mime: String get() = if (tiffColorSpace == null) settings.format.mime else "image/tiff"
    val fileExtension: String get() = if (tiffColorSpace == null) settings.format.extension else "tif"
    val hdrSdrJpeg: Boolean get() = hdrWhitePoint != null && settings.format == ImageExportFormat.JPEG

    init {
        val hdrConversion = hdrWhitePoint != null || hdrPqOutput
        val sizedRaw = sizedPrecision && precisionFormat.supportsRawSizedDelivery()
        require(precisionFormat.isHdrLinear() == hdrConversion &&
            (!hdrConversion || precision != null) &&
            !(hdrWhitePoint != null && hdrPqOutput) &&
            (!hdrConversion || tiffColorSpace == null ||
                hdrWhitePoint != null && tiffColorSpace == hdrSdrColorSpace && !sharpenTiffOutput)) {
            "Native HDR export requires an explicit SDR tone map or HDR PQ conversion."
        }
        if (hdrSdrJpeg) {
            val original = requireNotNull(precision)
            require(tiffColorSpace == null && hdrSdrColorSpace == PrecisionTiff16.ColorSpace.SRGB &&
                !sizedPrecision && settings == hdrSdrJpegSettings(original.width, original.height)) {
                "HDR JPEG requires the fitted sRGB output with a white background."
            }
        }
        require(hdrSdrColorSpace == PrecisionTiff16.ColorSpace.SRGB || hdrWhitePoint != null) {
            "A Display P3 HDR delivery requires an explicit SDR tone map."
        }
        require(!sharpenTiffOutput || (precision != null && tiffColorSpace != null)) {
            "Output sharpening requires a verified 16-bit TIFF export."
        }
        require(!sharpenPngOutput || (precision != null && tiffColorSpace == null && !hdrConversion &&
            (sizedPrecision || PrecisionPng16.supportsStandardDimensions(precision.width, precision.height)))) {
            "Output sharpening requires a verified SDR PNG export within the native sharpening size limit."
        }
        require(!displayP3Png || (precision != null && (precisionFormat.supportsWorkingProfile() || sizedRaw) &&
            tiffColorSpace == null && !hdrConversion)) {
            "Display P3 PNG export requires a supported managed or sized RAW source."
        }
        require(!protectCatalogOriginal || (precision != null &&
            (precisionFormat.supportsWorkingProfile() || precisionFormat == RegularPrecisionFormat.DNG ||
                RegularRawCameraCapability.forFormat(precisionFormat) != null))) {
            "Catalog precision protection requires a verified native PNG16, TIFF16 or RAW source."
        }
        layeredPrecisionParent?.let {
            require(precision != null && precisionFormat == RegularPrecisionFormat.PNG16 &&
                precision.assignedSourceProfile == null && it.mode == NativeWorkMode.PRO &&
                it.bytes in 1..NativeWorkFiles.MAX_PRO_BYTES) {
                "Layered precision export requires a verified Pro revision and 16-bit PNG."
            }
            NativeWorkCodec.checkedSha(it.sha)
        }
        require(precision?.assignedSourceProfile == null || !protectCatalogOriginal) {
            "Explicitly assigned originals must use a Regular photo request."
        }
        require(precision == null || precision.matchesFormat(precisionFormat)) {
            "The verified precision source does not match this format."
        }
        require(edits.precisionProfile.isNeutral || (precision != null && precisionFormat.supportsWorkingProfile())) {
            "This photo cannot export working-profile edits."
        }
        edits.precisionLens.calibrationProfile?.let {
            require(it.matchesSource(precisionFormat, precision)) {
                "The lens calibration does not match this source."
            }
        }
        require(precision != null || (precisionFormat == RegularPrecisionFormat.PNG16 &&
            tiffColorSpace == null && edits.precisionLens.isNeutral && edits.precisionDetail.isNeutral &&
            edits.precisionPerspective.isNeutral && edits.precisionWhiteBalance.isNeutral &&
            edits.precisionTone.isNeutral && edits.precisionCurve.isNeutral && edits.precisionSaturation.isNeutral &&
            edits.precisionComponentCurves.isNeutral && edits.precisionColorMixer.isNeutral))
        require(!sharpenSdrPng || (precision == null && settings.format == ImageExportFormat.PNG &&
            canSharpenOrdinaryOutput(source))) {
            "Ordinary output sharpening requires an SDR PNG export."
        }
        require(sharpenSdrTiff == null || (precision == null && settings.format == ImageExportFormat.TIFF &&
            canSharpenOrdinaryOutput(source) &&
            (catalogIdentity == null || (catalogIdentity.sha256 == sharpenSdrTiff.sha256 &&
                catalogIdentity.byteLength == sharpenSdrTiff.bytes)))) {
            "TIFF output sharpening requires a verified ordinary original."
        }
        if (catalogIdentity != null) {
            require(precision == null && source.scheme == "content" && !source.authority.isNullOrEmpty()) {
                "Verified catalog export requires an ordinary content source."
            }
        }
        if (jpegMetadata != null) {
            require(precision == null && settings.format == ImageExportFormat.JPEG &&
                source.scheme == "content" && !source.authority.isNullOrEmpty()) {
                "Selected metadata requires an ordinary JPEG export."
            }
            if (catalogIdentity != null) {
                require(jpegMetadata.source == RegularJpegMetadata.Source(catalogIdentity.sha256, catalogIdentity.byteLength)) {
                    "The JPEG metadata source differs from the verified catalog photo."
                }
            }
        }
        require(nativeRights == null || (sizedPrecision && nativeRights.usageTerms == null)) {
            "Native output credit and copyright require a sized 16-bit export."
        }
        if (sizedPrecision) {
            val format = if (tiffColorSpace == null) ImageExportFormat.PNG else ImageExportFormat.TIFF
            val outputSize = settings.nativeDeliverySize()
            val hasNativeRows = precisionFormat.supportsWorkingProfile() || hdrWhitePoint != null || sizedRaw || hdrPqOutput
            require(precision != null && hasNativeRows && outputSize != null &&
                settings.format == format && settings.quality == precisionExportSettings.quality &&
                (!hdrPqOutput || PrecisionPng16.supportsStandardDimensions(outputSize.width, outputSize.height))) {
                "Choose supported dimensions for 16-bit PNG or TIFF delivery."
            }
        }
        if (precision != null) {
            require(source.scheme == "content" && !source.authority.isNullOrEmpty()) {
                "A content source is required for 16-bit PNG export."
            }
            require(hdrSdrJpeg || sizedPrecision || settings == precisionExportSettings) {
                "16-bit PNG export requires the original dimensions."
            }
            require(edits.supportsPrecisionRecipe()) { "This 16-bit export recipe contains unsupported edits." }
        }
    }

    fun encode(): String {
        val photo = if (precision == null) JSONObject().apply {
            put("source", source.toString())
            put("edits", EditDocumentCodec.encodeBounded(edits))
            catalogIdentity?.let { identity ->
                put("catalogSchema", CATALOG_SOURCE_SCHEMA)
                put("catalogSource", JSONObject().apply {
                    put("sha256", identity.sha256)
                    put("bytes", identity.byteLength)
                })
            }
            jpegMetadata?.let { selection ->
                put("jpegMetadataSchema", JPEG_METADATA_SCHEMA)
                put("jpegMetadata", selection.encode())
            }
            if (sharpenSdrPng) put(SDR_PNG_OUTPUT_FIELD, LINEAR_LUMA_SHARPENING)
            sharpenSdrTiff?.let { proof ->
                put(SDR_TIFF_OUTPUT_FIELD, JSONObject()
                    .put("algorithm", LINEAR_LUMA_SHARPENING)
                    .put("sha256", proof.sha256).put("bytes", proof.bytes)
                    .put("width", proof.size.width).put("height", proof.size.height))
            }
        } else JSONObject().apply {
            put("precisionSchema", when {
                hdrSdrJpeg -> HDR_SDR_JPEG_SCHEMA
                hdrWhitePoint != null && tiffColorSpace != null -> HDR_SDR_TIFF_SCHEMA
                hdrSdrColorSpace == PrecisionTiff16.ColorSpace.DISPLAY_P3 ->
                    if (precisionFormat == RegularPrecisionFormat.REC2020_PQ_PNG16) PQ_IMPORT_SDR_P3_PNG_SCHEMA
                    else HDR_SDR_P3_PNG_SCHEMA
                hdrWhitePoint != null && precisionFormat == RegularPrecisionFormat.REC2020_PQ_PNG16 ->
                    PQ_IMPORT_SDR_PNG_SCHEMA
                hdrPqOutput && precisionFormat == RegularPrecisionFormat.REC2020_PQ_PNG16 -> PQ_IMPORT_PQ_PNG_SCHEMA
                hdrWhitePoint != null -> HDR_SDR_PNG_SCHEMA
                hdrPqOutput -> HDR_PQ_PNG_SCHEMA
                displayP3Png && sharpenPngOutput -> DISPLAY_P3_SHARPENED_PNG_SCHEMA
                displayP3Png -> DISPLAY_P3_PNG_SCHEMA
                sharpenTiffOutput -> TIFF_SHARPENED_SCHEMA
                tiffColorSpace != null -> TIFF_PRECISION_SCHEMA
                precisionFormat == RegularPrecisionFormat.DNG -> DNG_PRECISION_SCHEMA
                precisionFormat == RegularPrecisionFormat.NIKON_D1H_NEF -> NIKON_D1H_NEF_SCHEMA
                precisionFormat == RegularPrecisionFormat.NIKON_D2H_NEF -> NIKON_D2H_NEF_SCHEMA
                precisionFormat == RegularPrecisionFormat.CANON_350D_CR2 -> CANON_350D_CR2_SCHEMA
                precisionFormat == RegularPrecisionFormat.CANON_450D_CR2 -> CANON_450D_CR2_SCHEMA
                precisionFormat == RegularPrecisionFormat.CANON_400D_CR2 -> CANON_400D_CR2_SCHEMA
                precisionFormat == RegularPrecisionFormat.CANON_40D_CR2 -> CANON_40D_CR2_SCHEMA
                precisionFormat == RegularPrecisionFormat.CANON_30D_CR2 -> CANON_30D_CR2_SCHEMA
                precisionFormat == RegularPrecisionFormat.CANON_1000D_CR2 -> CANON_1000D_CR2_SCHEMA
                precisionFormat == RegularPrecisionFormat.CANON_500D_CR2 -> CANON_500D_CR2_SCHEMA
                precisionFormat == RegularPrecisionFormat.CANON_20D_CR2 -> CANON_20D_CR2_SCHEMA
                precisionFormat == RegularPrecisionFormat.SONY_A7S_III_ARW -> SONY_A7S_III_ARW_SCHEMA
                precisionFormat == RegularPrecisionFormat.TIFF16 -> TIFF_TO_PNG_SCHEMA
                precisionFormat == RegularPrecisionFormat.FOCUS_FLOAT -> FOCUS_TO_PNG_SCHEMA
                precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT -> PANORAMA_TO_PNG_SCHEMA
                else -> PRECISION_SCHEMA
            })
            hdrWhitePoint?.let { put("hdrWhitePoint", it.multiplier) }
            if (sharpenPngOutput) put(OUTPUT_SHARPENING_FIELD, LINEAR_LUMA_SHARPENING)
            if (protectCatalogOriginal) put(PROTECTED_CATALOG_PRECISION_FIELD, true)
            layeredPrecisionParent?.let {
                put(LAYERED_PRECISION_PARENT_FIELD, JSONObject().put("sha", it.sha).put("bytes", it.bytes))
            }
            if (sizedPrecision) put(SIZED_PRECISION_FIELD, if (settings.customSize == null) 1 else 2)
            nativeRights?.let { rights ->
                put(NATIVE_RIGHTS_FIELD, JSONObject().apply {
                    put("version", NATIVE_RIGHTS_VERSION)
                    rights.creditLine?.let { put("credit", it) }
                    rights.copyrightNotice?.let { put("copyright", it) }
                })
            }
            if (hdrSdrJpeg || tiffColorSpace != null || displayP3Png) put("sourceFormat", precisionFormat.name)
            tiffColorSpace?.let { put("workingSpace", it.name) }
            put("precisionSource", JSONObject().apply {
                put("uri", source.toString())
                put("sha256", precision.sha256)
                put("bytes", precision.byteLength)
                put("width", precision.width)
                put("height", precision.height)
                precision.assignedSourceProfile?.let {
                    put(PRECISION_ASSIGNMENT_FIELD, JSONObject().put("version", PRECISION_ASSIGNMENT_VERSION)
                        .put("profile", it.token))
                }
            })
            put("exposureBits", edits.grade.exposure.toRawBits())
            if (!edits.precisionLens.isManualNeutral) put("lens", edits.precisionLens.wire())
            edits.precisionLens.calibrationProfile?.let { put("lensCalibration", it.wire()) }
            if (edits.precisionLens.useVignetteWithCalibration) put(CALIBRATED_VIGNETTE_FIELD, true)
            if (edits.precisionLens.useFringeWithCalibration) put(CALIBRATED_FRINGE_FIELD, true)
            if (edits.precisionLens.useDistortionWithCalibration) put(CALIBRATED_DISTORTION_FIELD, true)
            if (!edits.precisionDetail.isNeutral) put("detail", edits.precisionDetail.wire())
            if (!edits.precisionProfile.isNeutral) put("profile", edits.precisionProfile.wire())
            if (!edits.precisionPerspective.isNeutral) put("perspective", edits.precisionPerspective.wire())
            if (!edits.precisionWhiteBalance.isNeutral) put("whiteBalance", edits.precisionWhiteBalance.wire())
            if (!edits.precisionTone.isNeutral) put("tone", edits.precisionTone.wire())
            if (!edits.precisionCurve.isNeutral) put("masterCurve", edits.precisionCurve.wire())
            if (!edits.precisionSaturation.isNeutral) put("saturation", edits.precisionSaturation.wire())
            if (!edits.precisionComponentCurves.isNeutral) put("componentCurves", edits.precisionComponentCurves.wire())
            if (!edits.precisionColorMixer.isNeutral) put("colorMixer", edits.precisionColorMixer.wire())
        }
        return PendingImageRecipe(settings, photo.toString()).encode()
    }

    companion object {
        fun decode(pending: PendingExport): PhotoExportRequest? {
            if (pending.workspace != ExportWorkspace.PHOTO) return null
            val image = PendingImageRecipe.decode(pending.recipe) ?: return null
            return try {
                val photo = JSONObject(image.payload)
                if (photo.has(SDR_PNG_OUTPUT_FIELD)) {
                    decodeSdrPngOutput(photo, image.settings)?.takeIf {
                        it.mime == pending.mime && it.encode() == pending.recipe
                    }
                } else if (photo.has(SDR_TIFF_OUTPUT_FIELD)) {
                    decodeSdrTiffOutput(photo, image.settings)?.takeIf {
                        it.mime == pending.mime && it.encode() == pending.recipe
                    }
                } else if (photo.has("precisionSchema") || photo.has("precisionSource") || photo.has("exposureBits") ||
                    photo.has("sourceFormat") || photo.has("workingSpace") || photo.has("perspective") ||
                    photo.has("lensCalibration") || photo.has("whiteBalance") || photo.has("tone") ||
                    photo.has("masterCurve") || photo.has("saturation") || photo.has("componentCurves") ||
                    photo.has("colorMixer") || photo.has(OUTPUT_SHARPENING_FIELD) || photo.has(SIZED_PRECISION_FIELD) ||
                    photo.has(LAYERED_PRECISION_PARENT_FIELD)) {
                    decodePrecision(photo, image.settings)?.takeIf { it.mime == pending.mime && it.encode() == pending.recipe }
                } else if (photo.has("jpegMetadataSchema") || photo.has("jpegMetadata")) {
                    decodeJpegMetadata(photo, image.settings)?.takeIf { it.mime == pending.mime && it.encode() == pending.recipe }
                } else if (photo.has("catalogSchema") || photo.has("catalogSource")) {
                    decodeCatalog(photo, image.settings)?.takeIf { it.mime == pending.mime && it.encode() == pending.recipe }
                } else {
                    val source = Uri.parse(photo.getString("source"))
                    val edits = EditDocumentCodec.decode(photo.getString("edits")) ?: return null
                    if (image.settings.format.mime != pending.mime || source.scheme != "content") return null
                    PhotoExportRequest(source, image.settings, edits).takeIf {
                        image.settings.customSize == null || it.encode() == pending.recipe
                    }
                }
            } catch (_: Exception) { null }
        }

        private fun decodeJpegMetadata(photo: JSONObject, settings: ExportSettings): PhotoExportRequest? {
            val hasCatalog = photo.has("catalogSchema") || photo.has("catalogSource")
            if (photo.length() != (if (hasCatalog) 6 else 4) ||
                photo.get("jpegMetadataSchema") != JPEG_METADATA_SCHEMA) return null
            val catalog = if (hasCatalog) decodeCatalogIdentity(photo) ?: return null else null
            val edits = EditDocumentCodec.decode(photo.get("edits") as String) ?: return null
            val selection = RegularJpegMetadata.Selection.decode(photo.getJSONObject("jpegMetadata"))
            return PhotoExportRequest(Uri.parse(photo.get("source") as String), settings, edits,
                catalogIdentity = catalog, jpegMetadata = selection)
        }

        private fun decodeSdrPngOutput(photo: JSONObject, settings: ExportSettings): PhotoExportRequest? {
            val hasCatalog = photo.has("catalogSchema") || photo.has("catalogSource")
            if (photo.length() != (if (hasCatalog) 5 else 3) ||
                photo.get(SDR_PNG_OUTPUT_FIELD) != LINEAR_LUMA_SHARPENING) return null
            val catalog = if (hasCatalog) decodeCatalogIdentity(photo) ?: return null else null
            val edits = EditDocumentCodec.decode(photo.get("edits") as String) ?: return null
            return PhotoExportRequest(Uri.parse(photo.get("source") as String), settings, edits,
                catalogIdentity = catalog, sharpenSdrPng = true)
        }

        private fun decodeSdrTiffOutput(photo: JSONObject, settings: ExportSettings): PhotoExportRequest? {
            val hasCatalog = photo.has("catalogSchema") || photo.has("catalogSource")
            if (settings.format != ImageExportFormat.TIFF || photo.length() != (if (hasCatalog) 5 else 3)) return null
            val proof = photo.getJSONObject(SDR_TIFF_OUTPUT_FIELD)
            if (proof.length() != 5 || proof.get("algorithm") != LINEAR_LUMA_SHARPENING) return null
            val bytes = when (val count = proof.get("bytes")) {
                is Int -> count.toLong()
                is Long -> count
                else -> return null
            }
            val identity = ProMaskSourceRef(proof.get("sha256") as String, bytes,
                ProPixelSize(proof.get("width") as Int, proof.get("height") as Int))
            val catalog = if (hasCatalog) decodeCatalogIdentity(photo) ?: return null else null
            val edits = EditDocumentCodec.decode(photo.get("edits") as String) ?: return null
            return PhotoExportRequest(Uri.parse(photo.get("source") as String), settings, edits,
                catalogIdentity = catalog, sharpenSdrTiff = identity)
        }

        private fun decodeCatalog(photo: JSONObject, settings: ExportSettings): PhotoExportRequest? {
            if (photo.length() != 4) return null
            val identity = decodeCatalogIdentity(photo) ?: return null
            val edits = EditDocumentCodec.decode(photo.get("edits") as String) ?: return null
            return PhotoExportRequest(Uri.parse(photo.get("source") as String), settings, edits, catalogIdentity = identity)
        }

        private fun decodeCatalogIdentity(photo: JSONObject): CatalogMediaIdentity? {
            if (photo.get("catalogSchema") != CATALOG_SOURCE_SCHEMA) return null
            val source = photo.getJSONObject("catalogSource")
            if (source.length() != 2) return null
            val bytes = when (val stored = source.get("bytes")) {
                is Int -> stored.toLong()
                is Long -> stored
                else -> return null
            }
            return CatalogMediaIdentity(source.get("sha256") as String, bytes)
        }

        private fun decodePrecision(photo: JSONObject, settings: ExportSettings): PhotoExportRequest? {
            val schema = photo.get("precisionSchema")
            val sharpenedDisplayP3Png = schema == DISPLAY_P3_SHARPENED_PNG_SCHEMA
            val displayP3Png = schema == DISPLAY_P3_PNG_SCHEMA || sharpenedDisplayP3Png
            val sharpenTiffOutput = schema == TIFF_SHARPENED_SCHEMA
            val hdrSdrTiff = schema == HDR_SDR_TIFF_SCHEMA
            val hdrSdrJpeg = schema == HDR_SDR_JPEG_SCHEMA
            val isTiff = schema == TIFF_PRECISION_SCHEMA || sharpenTiffOutput || hdrSdrTiff
            val hdrPqOutput = schema == HDR_PQ_PNG_SCHEMA || schema == PQ_IMPORT_PQ_PNG_SCHEMA
            val hdrSdrP3 = schema == HDR_SDR_P3_PNG_SCHEMA || schema == PQ_IMPORT_SDR_P3_PNG_SCHEMA
            val hdrWhitePoint = if (hdrSdrJpeg || hdrSdrTiff || hdrSdrP3 ||
                schema == HDR_SDR_PNG_SCHEMA || schema == PQ_IMPORT_SDR_PNG_SCHEMA) {
                RegularHdrWhitePoint.fromWire(photo.get("hdrWhitePoint")) ?: return null
            } else null
            val sharpenPngOutput = photo.has(OUTPUT_SHARPENING_FIELD)
            val protectCatalogOriginal = photo.has(PROTECTED_CATALOG_PRECISION_FIELD)
            val sizedPrecision = photo.has(SIZED_PRECISION_FIELD)
            val layeredParent = if (photo.has(LAYERED_PRECISION_PARENT_FIELD)) {
                val proof = photo.getJSONObject(LAYERED_PRECISION_PARENT_FIELD)
                if (proof.length() != 2) return null
                val bytes = when (val stored = proof.get("bytes")) {
                    is Int -> stored.toLong()
                    is Long -> stored
                    else -> return null
                }
                NativeRevisionRef(NativeWorkMode.PRO, NativeWorkCodec.checkedSha(proof.get("sha") as String), bytes)
            } else null
            if (sizedPrecision) {
                val sizeVersion = if (settings.customSize == null) 1 else 2
                if (photo.get(SIZED_PRECISION_FIELD) != sizeVersion) return null
            }
            val nativeRights = if (photo.has(NATIVE_RIGHTS_FIELD)) {
                val fields = photo.getJSONObject(NATIVE_RIGHTS_FIELD)
                if (fields.get("version") != NATIVE_RIGHTS_VERSION) return null
                val credit = if (fields.has("credit")) fields.get("credit") as String else null
                val copyright = if (fields.has("copyright")) fields.get("copyright") as String else null
                val expected = 1 + (if (credit == null) 0 else 1) + (if (copyright == null) 0 else 1)
                if (fields.length() != expected) return null
                RegularJpegRights(creditLine = credit, copyrightNotice = copyright)
            } else null
            if (protectCatalogOriginal && photo.get(PROTECTED_CATALOG_PRECISION_FIELD) != true) return null
            if (sharpenedDisplayP3Png && !sharpenPngOutput) return null
            if (sharpenPngOutput && (isTiff || hdrWhitePoint != null || hdrPqOutput ||
                schema == DISPLAY_P3_PNG_SCHEMA || photo.get(OUTPUT_SHARPENING_FIELD) != LINEAR_LUMA_SHARPENING)) return null
            val lens = if (photo.has("lens")) {
                RegularLensEdits.read(photo.get("lens") as String) ?: return null
            } else RegularLensEdits()
            val calibration = if (photo.has("lensCalibration")) {
                RegularLensProfile.read(photo.get("lensCalibration") as String) ?: return null
            } else null
            val calibratedVignette = photo.has(CALIBRATED_VIGNETTE_FIELD)
            if (calibratedVignette && (calibration == null || photo.get(CALIBRATED_VIGNETTE_FIELD) != true)) return null
            val calibratedFringe = photo.has(CALIBRATED_FRINGE_FIELD)
            if (calibratedFringe && (calibration == null || photo.get(CALIBRATED_FRINGE_FIELD) != true)) return null
            val calibratedDistortion = photo.has(CALIBRATED_DISTORTION_FIELD)
            if (calibratedDistortion && (calibration == null || photo.get(CALIBRATED_DISTORTION_FIELD) != true)) return null
            val schemaFields = when {
                hdrSdrTiff -> 6
                hdrSdrJpeg || isTiff -> 5
                hdrWhitePoint != null || displayP3Png -> 4
                else -> 3
            }
            val detail = if (photo.has("detail")) {
                RegularDetailEdits.read(photo.get("detail") as String) ?: return null
            } else RegularDetailEdits()
            val profile = if (photo.has("profile")) {
                RegularProfileEdits.read(photo.get("profile") as String) ?: return null
            } else RegularProfileEdits()
            val perspective = if (photo.has("perspective")) {
                RegularPerspectiveEdits.read(photo.get("perspective") as String) ?: return null
            } else RegularPerspectiveEdits()
            val whiteBalance = if (photo.has("whiteBalance")) {
                RegularWhiteBalanceEdits.read(photo.get("whiteBalance") as String) ?: return null
            } else RegularWhiteBalanceEdits()
            val tone = if (photo.has("tone")) {
                RegularPrecisionToneEdits.read(photo.get("tone") as String) ?: return null
            } else RegularPrecisionToneEdits()
            val curve = if (photo.has("masterCurve")) {
                RegularPrecisionCurveEdits.read(photo.get("masterCurve") as String) ?: return null
            } else RegularPrecisionCurveEdits()
            val saturation = if (photo.has("saturation")) {
                RegularPrecisionSaturationEdits.read(photo.get("saturation") as String) ?: return null
            } else RegularPrecisionSaturationEdits()
            val componentCurves = if (photo.has("componentCurves")) {
                RegularPrecisionChannelCurvesEdits.read(photo.get("componentCurves") as String) ?: return null
            } else RegularPrecisionChannelCurvesEdits()
            val mixer = if (photo.has("colorMixer")) {
                RegularPrecisionColorMixerEdits.read(photo.get("colorMixer") as String) ?: return null
            } else RegularPrecisionColorMixerEdits.NEUTRAL
            val optional = (if (lens.isManualNeutral) 0 else 1) + (if (calibration == null) 0 else 1) +
                (if (detail.isNeutral) 0 else 1) + (if (profile.isNeutral) 0 else 1) +
                (if (perspective.isNeutral) 0 else 1) + (if (whiteBalance.isNeutral) 0 else 1) +
                (if (tone.isNeutral) 0 else 1) + (if (curve.isNeutral) 0 else 1) +
                (if (saturation.isNeutral) 0 else 1) + (if (componentCurves.isNeutral) 0 else 1) +
                (if (mixer.isNeutral) 0 else 1) + (if (sharpenPngOutput) 1 else 0) +
                (if (protectCatalogOriginal) 1 else 0) + (if (calibratedVignette) 1 else 0) +
                (if (calibratedFringe) 1 else 0) + (if (calibratedDistortion) 1 else 0) +
                (if (sizedPrecision) 1 else 0) + (if (layeredParent == null) 0 else 1) +
                (if (nativeRights == null) 0 else 1)
            if (photo.length() != schemaFields + optional) return null
            val format = when (schema) {
                PRECISION_SCHEMA -> RegularPrecisionFormat.PNG16
                DNG_PRECISION_SCHEMA -> RegularPrecisionFormat.DNG
                NIKON_D1H_NEF_SCHEMA -> RegularPrecisionFormat.NIKON_D1H_NEF
                NIKON_D2H_NEF_SCHEMA -> RegularPrecisionFormat.NIKON_D2H_NEF
                CANON_350D_CR2_SCHEMA -> RegularPrecisionFormat.CANON_350D_CR2
                CANON_450D_CR2_SCHEMA -> RegularPrecisionFormat.CANON_450D_CR2
                CANON_400D_CR2_SCHEMA -> RegularPrecisionFormat.CANON_400D_CR2
                CANON_40D_CR2_SCHEMA -> RegularPrecisionFormat.CANON_40D_CR2
                CANON_30D_CR2_SCHEMA -> RegularPrecisionFormat.CANON_30D_CR2
                CANON_1000D_CR2_SCHEMA -> RegularPrecisionFormat.CANON_1000D_CR2
                CANON_500D_CR2_SCHEMA -> RegularPrecisionFormat.CANON_500D_CR2
                CANON_20D_CR2_SCHEMA -> RegularPrecisionFormat.CANON_20D_CR2
                SONY_A7S_III_ARW_SCHEMA -> RegularPrecisionFormat.SONY_A7S_III_ARW
                TIFF_TO_PNG_SCHEMA -> RegularPrecisionFormat.TIFF16
                FOCUS_TO_PNG_SCHEMA -> RegularPrecisionFormat.FOCUS_FLOAT
                PANORAMA_TO_PNG_SCHEMA -> RegularPrecisionFormat.PANORAMA_FLOAT
                HDR_SDR_PNG_SCHEMA, HDR_SDR_P3_PNG_SCHEMA, HDR_PQ_PNG_SCHEMA -> RegularPrecisionFormat.HDR_FLOAT
                PQ_IMPORT_SDR_PNG_SCHEMA, PQ_IMPORT_SDR_P3_PNG_SCHEMA, PQ_IMPORT_PQ_PNG_SCHEMA ->
                    RegularPrecisionFormat.REC2020_PQ_PNG16
                HDR_SDR_JPEG_SCHEMA, HDR_SDR_TIFF_SCHEMA, TIFF_PRECISION_SCHEMA, TIFF_SHARPENED_SCHEMA,
                DISPLAY_P3_PNG_SCHEMA, DISPLAY_P3_SHARPENED_PNG_SCHEMA ->
                    RegularPrecisionFormat.valueOf(photo.get("sourceFormat") as String)
                else -> return null
            }
            val tiffSpace = if (isTiff) PrecisionTiff16.ColorSpace.valueOf(photo.get("workingSpace") as String) else null
            val source = photo.getJSONObject("precisionSource")
            val hasAssignment = source.has(PRECISION_ASSIGNMENT_FIELD)
            if (source.length() != (if (hasAssignment) 6 else 5)) return null
            val assignment = if (hasAssignment) {
                if (!format.supportsWorkingProfile() || protectCatalogOriginal) return null
                val proof = source.getJSONObject(PRECISION_ASSIGNMENT_FIELD)
                if (proof.length() != 2 || proof.get("version") != PRECISION_ASSIGNMENT_VERSION) return null
                RegularWorkingProfile.fromToken(proof.get("profile") as String) ?: return null
            } else null
            val bytes = when (val stored = source.get("bytes")) {
                is Int -> stored.toLong()
                is Long -> stored
                else -> return null
            }
            val identity = RegularPrecisionSource.Identity(
                sha256 = source.get("sha256") as String,
                byteLength = bytes,
                width = source.get("width") as Int,
                height = source.get("height") as Int,
                assignedSourceProfile = assignment
            )
            val exposure = Float.fromBits(photo.get("exposureBits") as Int)
            return PhotoExportRequest(
                Uri.parse(source.get("uri") as String),
                settings,
                EditDocument(grade = Grade(exposure = exposure),
                    precisionLens = lens.copy(calibrationProfile = calibration,
                        useVignetteWithCalibration = calibratedVignette, useFringeWithCalibration = calibratedFringe,
                        useDistortionWithCalibration = calibratedDistortion),
                    precisionDetail = detail, precisionProfile = profile, precisionPerspective = perspective,
                    precisionWhiteBalance = whiteBalance, precisionTone = tone, precisionCurve = curve,
                    precisionSaturation = saturation, precisionComponentCurves = componentCurves,
                    precisionColorMixer = mixer),
                identity,
                format,
                tiffSpace,
                hdrWhitePoint = hdrWhitePoint,
                sharpenTiffOutput = sharpenTiffOutput,
                sharpenPngOutput = sharpenPngOutput,
                hdrPqOutput = hdrPqOutput,
                displayP3Png = displayP3Png,
                protectCatalogOriginal = protectCatalogOriginal,
                hdrSdrColorSpace = when {
                    hdrSdrTiff -> requireNotNull(tiffSpace)
                    hdrSdrP3 -> PrecisionTiff16.ColorSpace.DISPLAY_P3
                    else -> PrecisionTiff16.ColorSpace.SRGB
                },
                sizedPrecision = sizedPrecision,
                layeredPrecisionParent = layeredParent,
                nativeRights = nativeRights
            )
        }
    }
}

private fun matchesExportPhoto(
    owner: String?, source: Uri, edits: EditDocument,
    liveOwner: String?, liveSource: Uri?, document: EditDocument
): Boolean = owner != null && owner == liveOwner && source == liveSource && edits == document

internal class CompletedPhotoExport(
    private val nativeOwnerId: String?,
    private val source: Uri,
    private val document: EditDocument,
    val message: String
) {
    fun currentMessage(owner: String, uri: Uri?, edits: EditDocument): String? =
        message.takeIf { matchesExportPhoto(nativeOwnerId, source, document, owner, uri, edits) }
}

private data class RetainedPhotoExport(val record: PendingExport, val failure: String? = null)

private class RecoveryPromptMount {
    var active = false
}

internal val LocalRegularPngFirstWrite =
    staticCompositionLocalOf<((PendingExport, Uri, Int) -> Unit)?> { null }

private class RegularPngFirstWriteStream(
    private val destination: OutputStream,
    onFirstWrite: (Int) -> Unit
) : OutputStream() {
    private var firstWrite: ((Int) -> Unit)? = onFirstWrite

    override fun write(byte: Int) {
        destination.write(byte)
        notifyFirstWrite(1)
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        destination.write(bytes, offset, length)
        notifyFirstWrite(length)
    }

    override fun flush() = destination.flush()

    override fun close() = destination.close()

    private fun notifyFirstWrite(length: Int) {
        if (length <= 0) return
        val notify = firstWrite ?: return
        firstWrite = null
        notify(length)
    }
}

internal class PhotoExportController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val journal: PendingExportJournal,
    restorePending: Boolean,
    private val onExportStage: ((String) -> Unit)?,
    private val onRegularPngFirstWrite: ((PendingExport, Uri, Int) -> Unit)?,
    private val onCompletion: ((CompletedPhotoExport) -> Unit)?,
    private val report: (String) -> Unit
) {
    constructor(
        context: Context,
        scope: CoroutineScope,
        journal: PendingExportJournal,
        restorePending: Boolean,
        onExportStage: ((String) -> Unit)?,
        onRegularPngFirstWrite: ((PendingExport, Uri, Int) -> Unit)?,
        report: (String) -> Unit
    ) : this(context, scope, journal, restorePending, onExportStage, onRegularPngFirstWrite, null, report)

    constructor(
        context: Context,
        scope: CoroutineScope,
        journal: PendingExportJournal,
        restorePending: Boolean,
        onExportStage: ((String) -> Unit)?,
        report: (String) -> Unit
    ) : this(context, scope, journal, restorePending, onExportStage, onRegularPngFirstWrite = null, report = report)

    constructor(
        context: Context,
        scope: CoroutineScope,
        journal: PendingExportJournal,
        restorePending: Boolean,
        report: (String) -> Unit
    ) : this(context, scope, journal, restorePending, onExportStage = null, report = report)

    private val resolver = context.contentResolver
    private val exportMaxPixels = GeometryMath.safeExportPixels(
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).memoryClass
    )
    val customExportPixelLimit = minOf(exportMaxPixels, ExportPixelSize.MAX_PIXELS)
    private val initial = if (restorePending) journal.read(ExportWorkspace.PHOTO) else null
    val initialRecoveryId: String? = initial?.id
    val nativeRecoveryExpected: Boolean = initial?.restoreNativeDraft == true
    val recoveredRequest = initial?.takeIf { it.restoreNativeDraft }?.let(PhotoExportRequest::decode)
    val recoveredOwnerId: String? = initial?.let { it.nativeOwnerId ?: it.id }
    private val running = mutableStateOf(false)
    val inProgress: State<Boolean> = running
    @Volatile
    var copyingOrdinaryPng: Boolean = false
        private set
    private var completed by mutableStateOf<CompletedPhotoExport?>(null)

    fun completedMessage(nativeOwnerId: String, source: Uri?, document: EditDocument): String? =
        completed?.currentMessage(nativeOwnerId, source, document)

    private var retained by mutableStateOf(initial?.let { RetainedPhotoExport(it) })
    var pending: PendingExport?
        get() = retained?.record
        private set(record) {
            val previous = retained
            if (previous?.record != record && recoveryVisible) recoveryVisible = record != null
            retained = if (record == null) null else RetainedPhotoExport(
                record,
                previous?.takeIf { it.record.id == record.id }?.failure
            )
        }

    fun recoveryFailure(record: PendingExport): String? =
        retained?.takeIf { it.record.id == record.id }?.failure

    var launchId by mutableStateOf<String?>(null)
        private set
    // Each presentation owns a distinct token, even across hide/reopen within one frame.
    var recoveryId by mutableStateOf<Any?>(if (initial == null) null else Any())
        private set
    var recoveryVisible: Boolean
        get() = recoveryId != null
        private set(visible) { recoveryId = if (visible) Any() else null }
    var dialogId by mutableStateOf<Any?>(null)
        private set
    val dialogVisible: Boolean get() = dialogId != null
    var settings by mutableStateOf(recoveredRequest?.takeIf { it.precision == null }?.settings ?: ExportSettings())
        private set

    fun openDialog() { if (dialogId == null) dialogId = Any() }
    fun closeDialog() { dialogId = null }
    fun updateSettings(next: ExportSettings) { settings = next }
    fun hideRecovery() { recoveryVisible = false }

    fun takeRecoveryAction(id: Any, record: PendingExport): Boolean {
        if (recoveryId !== id || pending != record || running.value) return false
        // Retire all callbacks before delivery. If the journal fails, render a fresh prompt.
        recoveryId = Any()
        return true
    }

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
            onExportStage?.invoke("Destination claimed")
            write(output, request, claimed)
        } catch (error: Exception) {
            retainForRetry(record, error.message ?: "Could not start the export")
        }
    }

    fun request(
        source: Uri?,
        document: EditDocument,
        nativeOwnerId: String? = null,
        catalogIdentity: CatalogMediaIdentity? = null,
        jpegMetadata: RegularJpegMetadata.Selection? = null,
        sharpenSdrPng: Boolean = false,
        sharpenSdrTiff: ProMaskSourceRef? = null
    ) = requestExport(source, nativeOwnerId) {
        PhotoExportRequest(it, settings, document, catalogIdentity = catalogIdentity,
            jpegMetadata = jpegMetadata, sharpenSdrPng = sharpenSdrPng, sharpenSdrTiff = sharpenSdrTiff)
    }

    fun requestPrecision(
        source: Uri?,
        identity: RegularPrecisionSource.Identity,
        document: EditDocument,
        nativeOwnerId: String? = null,
        format: RegularPrecisionFormat = RegularPrecisionFormat.PNG16,
        tiffColorSpace: PrecisionTiff16.ColorSpace? = null,
        sharpenTiffOutput: Boolean = false,
        sharpenPngOutput: Boolean = false,
        protectCatalogOriginal: Boolean = false,
        layeredPrecisionParent: NativeRevisionRef? = null
    ) = requestExport(source, nativeOwnerId) {
        PhotoExportRequest(it, precisionExportSettings, document, identity, format, tiffColorSpace,
            sharpenTiffOutput = sharpenTiffOutput, sharpenPngOutput = sharpenPngOutput,
            protectCatalogOriginal = protectCatalogOriginal, layeredPrecisionParent = layeredPrecisionParent)
    }

    fun requestSizedPrecision(
        source: Uri?, identity: RegularPrecisionSource.Identity, document: EditDocument,
        nativeOwnerId: String, format: RegularPrecisionFormat, settings: ExportSettings,
        colorSpace: PrecisionTiff16.ColorSpace, protectCatalogOriginal: Boolean,
        layeredPrecisionParent: NativeRevisionRef? = null,
        nativeRights: RegularJpegRights? = null,
        sharpenOutput: Boolean = false
    ) = requestExport(source, nativeOwnerId) {
        val tiff = settings.format == ImageExportFormat.TIFF
        PhotoExportRequest(it, settings, document, identity, format, colorSpace.takeIf { tiff },
            sharpenTiffOutput = tiff && sharpenOutput, sharpenPngOutput = !tiff && sharpenOutput,
            displayP3Png = !tiff && colorSpace == PrecisionTiff16.ColorSpace.DISPLAY_P3,
            protectCatalogOriginal = protectCatalogOriginal, sizedPrecision = true,
            layeredPrecisionParent = layeredPrecisionParent, nativeRights = nativeRights)
    }

    fun requestDisplayP3Png(
        source: Uri?, identity: RegularPrecisionSource.Identity, document: EditDocument,
        nativeOwnerId: String, format: RegularPrecisionFormat, sharpenOutput: Boolean = false,
        layeredPrecisionParent: NativeRevisionRef? = null
    ) = requestExport(source, nativeOwnerId) {
        PhotoExportRequest(it, precisionExportSettings, document, identity, format,
            displayP3Png = true, sharpenPngOutput = sharpenOutput,
            layeredPrecisionParent = layeredPrecisionParent)
    }

    fun requestHdrSdr(
        source: Uri?, identity: RegularPrecisionSource.Identity, document: EditDocument,
        nativeOwnerId: String, whitePoint: RegularHdrWhitePoint, format: RegularPrecisionFormat,
        colorSpace: PrecisionTiff16.ColorSpace, outputFormat: ImageExportFormat,
        sizedSettings: ExportSettings? = null, nativeRights: RegularJpegRights? = null
    ) = requestExport(source, nativeOwnerId) {
        val jpeg = outputFormat == ImageExportFormat.JPEG
        require(jpeg || outputFormat == ImageExportFormat.PNG || outputFormat == ImageExportFormat.TIFF)
        require(sizedSettings == null || sizedSettings.format == outputFormat)
        val settings = if (jpeg) requireNotNull(sizedSettings) else sizedSettings ?: precisionExportSettings
        PhotoExportRequest(it, settings, document, identity, format,
            tiffColorSpace = colorSpace.takeIf { outputFormat == ImageExportFormat.TIFF },
            hdrWhitePoint = whitePoint, hdrSdrColorSpace = colorSpace,
            sizedPrecision = !jpeg && sizedSettings != null, nativeRights = nativeRights)
    }

    fun requestHdrPqPng(
        source: Uri?, identity: RegularPrecisionSource.Identity, document: EditDocument, nativeOwnerId: String,
        format: RegularPrecisionFormat = RegularPrecisionFormat.HDR_FLOAT,
        sizedSettings: ExportSettings? = null, nativeRights: RegularJpegRights? = null
    ) = requestExport(source, nativeOwnerId) {
        PhotoExportRequest(it, sizedSettings ?: precisionExportSettings, document, identity, format,
            hdrPqOutput = true, sizedPrecision = sizedSettings != null, nativeRights = nativeRights)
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
            completed = null
            val request = buildRequest(source)
            requireSupportedDimensions(request.settings)
            val target = when {
                request.hdrWhitePoint != null -> "GZEditorPro_HDR_to_SDR"
                request.precision != null -> "GZEditorPro_16bit"
                request.settings.preset == SocialPreset.ORIGINAL -> "GZEditorPro_Edit"
                else -> "GZEditorPro_" + request.settings.preset.name
            }
            val record = journal.begin(ExportWorkspace.PHOTO, request.mime,
                target + "." + request.fileExtension, request.encode(), nativeOwnerId)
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

    private fun refreshRecovery(record: PendingExport, failure: String? = null) {
        if (pending != record || running.value) return
        // The attempted choice is spent. A refreshed snapshot never launches a picker on its own.
        launchId = null
        val current = try {
            journal.readPhotoRecovery()
        } catch (_: Exception) {
            val message = "Could not check the export request. Check storage and the previous destination before trying again."
            retained = RetainedPhotoExport(record, message)
            recoveryVisible = true
            report(message)
            return
        }
        if (current == null) {
            pending = null
            recoveryVisible = false
            report("The export request is no longer available. Check the previous destination before exporting again.")
            return
        }
        val message = when {
            current != record -> "The export request changed. Review it before choosing again."
            failure != null -> failure
            else -> "The export request could not be confirmed. Review it before choosing again."
        }
        retained = RetainedPhotoExport(current, message)
        recoveryVisible = true
        report(message)
    }

    fun retry(record: PendingExport) {
        if (running.value || pending != record) return
        val next = try {
            journal.retryPhotoRecovery(record)
        } catch (_: Exception) {
            return refreshRecovery(record, "Could not retry the export. Check the previous destination before trying again.")
        } ?: return refreshRecovery(record)
        completed = null
        pending = next
        recoveryVisible = false
        launchId = next.id
    }

    fun discard(record: PendingExport) {
        if (running.value || pending != record) return
        val discarded = try {
            journal.discardPhotoRecovery(record)
        } catch (_: Exception) {
            return refreshRecovery(record, "Could not clear the export request. Check storage and try again.")
        }
        if (!discarded) return refreshRecovery(record)
        pending = null
        recoveryVisible = false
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
        retained = RetainedPhotoExport(failed, message)
        recoveryVisible = true
        report(message)
    }

    private fun write(output: Uri, request: PhotoExportRequest, record: PendingExport) {
        val privateProvider = context.packageName + ".nativework"
        if (request.source == output || output.authority?.substringAfterLast('@').equals(privateProvider, ignoreCase = true)) {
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
                    val message = "Saved " + dimensions + " • Original unchanged"
                    val receipt = CompletedPhotoExport(record.nativeOwnerId, request.source, request.edits, message)
                    completed = receipt
                    onExportStage?.invoke("Completion acknowledged")
                    if (onCompletion != null) onCompletion(receipt) else report(message)
                }
            } catch (cancelled: CancellationException) {
                // Keep the recorded phase so a new host can offer a new destination.
                throw cancelled
            } catch (_: OutOfMemoryError) {
                onExportStage?.invoke("Writer failed: out of memory")
                retainForRetry(record, when {
                    request.precision == null -> "Not enough memory to export. Choose a smaller size."
                    request.hdrSdrJpeg -> "Not enough memory to create the HDR-to-SDR JPEG."
                    else -> "Export failed: not enough memory for this 16-bit image."
                })
            } catch (error: Exception) {
                onExportStage?.invoke("Writer failed: ${error.javaClass.simpleName}")
                retainForRetry(record, "Export failed: " + (error.message ?: "unknown error"))
            } finally {
                running.value = false
            }
        }
    }

    private suspend fun exportPrecision(output: Uri, request: PhotoExportRequest, record: PendingExport): String =
        withContext(Dispatchers.IO) {
            requireSupportedDimensions(request.settings)
            val identity = requireNotNull(request.precision)
            val layeredOriginals = request.layeredPrecisionParent?.let { parent ->
                val files = NativeWorkFiles(context)
                require(files.derivativeSha(request.source) == identity.sha256) {
                    "The 16-bit export source does not match the retained Pro revision."
                }
                NativeWorkCodec(files).layeredExportSources(parent, identity.sha256)
            }.orEmpty()
            val white = request.hdrWhitePoint
            val managedHdr = request.precisionFormat == RegularPrecisionFormat.HDR_FLOAT
            val importedPq = request.precisionFormat == RegularPrecisionFormat.REC2020_PQ_PNG16
            val hdrSdrP3 = request.hdrSdrColorSpace == PrecisionTiff16.ColorSpace.DISPLAY_P3
            // Verify the active HDR master after staging, including original-size PQ and sRGB PNG.
            // A retained native merge does not require its contributing photos to remain available.
            val recheckHdr = managedHdr || importedPq
            val assignedOriginal = identity.assignedSourceProfile != null
            // Both PNG16 and TIFF16 originals need the same protection with or without sharpening.
            val standalonePng = (request.precisionFormat == RegularPrecisionFormat.PNG16 ||
                request.precisionFormat == RegularPrecisionFormat.TIFF16) &&
                !assignedOriginal && !request.sizedPrecision && request.tiffColorSpace == null &&
                !request.displayP3Png && !request.protectCatalogOriginal && request.layeredPrecisionParent == null
            val recheckCameraOriginal = request.precisionFormat == RegularPrecisionFormat.SONY_A7S_III_ARW ||
                request.precisionFormat == RegularPrecisionFormat.CANON_500D_CR2
            val protectedCameraOriginal = when (request.precisionFormat) {
                RegularPrecisionFormat.CANON_30D_CR2 -> "Canon EOS 30D CR2"
                RegularPrecisionFormat.CANON_1000D_CR2 -> "Canon EOS 1000D CR2"
                RegularPrecisionFormat.CANON_500D_CR2 -> "Canon EOS 500D CR2"
                RegularPrecisionFormat.CANON_20D_CR2 -> "Canon EOS 20D CR2"
                RegularPrecisionFormat.SONY_A7S_III_ARW -> "Sony A7S III ARW"
                else -> null
            }
            var sourceStat: StructStat? = null
            val aliasMessage = if (managedHdr) "Choose a destination outside the native HDR source vault."
                else "Export destination cannot overwrite the original."
            fun refusePrivateSourceAlias() {
                val sourceAuthority = request.source.authority
                val privateSource = sourceAuthority == context.packageName + ".focusstack" ||
                    sourceAuthority == context.packageName + ".panoramastitch"
                if (privateSource && output.authority?.substringAfterLast('@').equals(sourceAuthority, ignoreCase = true)) {
                    throw IOException(aliasMessage)
                }
            }
            onExportStage?.invoke("Precision source open and decode started")
            val source = if (standalonePng) {
                if (request.sharpenPngOutput) refusePrivateSourceAlias()
                // The file key and the verified decoder input must come from the same open.
                readStandalonePngOriginal(request) { stat, input ->
                    sourceStat = stat
                    RegularDevelopSource.open(input, request.precisionFormat, identity) { ensureActive() }
                }
            } else if (managedHdr) {
                val nativeAuthority = context.packageName + ".hdrmerge"
                val packageAuthority = context.packageName + ".nativework"
                require(NativeWorkFiles(context).ownsRegularManagedSource(
                    request.source, identity, RegularPrecisionFormat.HDR_FLOAT
                )) { "The native HDR source is outside its private vault." }
                // Both private providers can expose alternate URIs for the same owner file.
                val outputAuthority = output.authority?.substringAfterLast('@')
                if (outputAuthority.equals(nativeAuthority, ignoreCase = true) ||
                    outputAuthority.equals(packageAuthority, ignoreCase = true)) {
                    throw IOException(aliasMessage)
                }
                val descriptor = resolver.openFileDescriptor(request.source, "r")
                    ?: throw IOException("The native HDR source is unavailable.")
                ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                    val stat = Os.fstat(descriptor.fileDescriptor)
                    require(OsConstants.S_ISREG(stat.st_mode)) { "The native HDR source is not a regular file." }
                    sourceStat = stat
                    RegularDevelopSource.open(input, request.precisionFormat, identity) { ensureActive() }
                }
            } else if (importedPq) {
                val descriptor = resolver.openFileDescriptor(request.source, "r")
                    ?: throw IOException("The original HDR PQ PNG is unavailable.")
                ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                    sourceStat = regularFileStat(descriptor)
                        ?: throw IOException("The HDR PQ source must be a readable regular document for export.")
                    RegularDevelopSource.open(input, request.precisionFormat, identity) { ensureActive() }
                }
            } else if (request.sharpenTiffOutput || request.sharpenPngOutput || request.displayP3Png ||
                request.sizedPrecision || layeredOriginals.isNotEmpty() ||
                assignedOriginal || request.protectCatalogOriginal ||
                RegularRawCameraCapability.forFormat(request.precisionFormat) != null) {
                refusePrivateSourceAlias()
                val descriptor = resolver.openAssetFileDescriptor(request.source, "r")
                    ?: throw IOException("The precision photo source is unavailable.")
                descriptor.use {
                    sourceStat = regularFileStat(it.parcelFileDescriptor)
                    if (protectedCameraOriginal != null && sourceStat == null) {
                        throw IOException("The original $protectedCameraOriginal must be a readable regular document for export.")
                    }
                    if (request.protectCatalogOriginal && sourceStat == null) {
                        throw IOException("The native Catalog original must be a readable regular document for protected export.")
                    }
                    if (assignedOriginal && sourceStat == null) {
                        throw IOException("The assigned original must be a readable regular document for protected export.")
                    }
                    if (request.sizedPrecision && sourceStat == null) {
                        throw IOException("The original must be a readable regular document for protected sized export.")
                    }
                    if (layeredOriginals.isNotEmpty() && sourceStat == null) {
                        throw IOException("The layered 16-bit image must be a readable regular document for export.")
                    }
                    if (request.displayP3Png && sourceStat == null) {
                        throw IOException("The original must be a readable regular document for a protected Display P3 PNG export.")
                    }
                    if (request.precisionFormat == RegularPrecisionFormat.NIKON_D2H_NEF) {
                        // A readable alias can be refused before developing and staging the full sensor image.
                        sourceStat?.let { stat -> verifyDistinctDestination(output, stat, aliasMessage) }
                    }
                    it.createInputStream().use { input ->
                        RegularDevelopSource.open(input, request.precisionFormat, identity) { ensureActive() }
                    }
                }
            } else {
                val input = resolver.openInputStream(request.source)
                    ?: throw IOException("The precision photo source is unavailable.")
                input.use {
                    RegularDevelopSource.open(it, request.precisionFormat, identity) { ensureActive() }
                }
            }
            onExportStage?.invoke("Precision source decoded and verified")
            val hdrInputs = if (managedHdr) (source as RegularHdrSource).recipe.inputs else emptyList()
            val catalogCameraRaw = request.protectCatalogOriginal &&
                RegularRawCameraCapability.forFormat(request.precisionFormat) != null
            var outputWidth = identity.width
            var outputHeight = identity.height
            writeStagedImage(context.cacheDir,
                openDestination = {
                    onExportStage?.invoke("Stage complete; opening destination")
                    if (standalonePng) {
                        openStandalonePngDestination(
                            output, request, requireNotNull(sourceStat), identity, aliasMessage, record
                        ) { ensureActive() }
                    } else if (managedHdr || assignedOriginal || importedPq || recheckHdr || protectedCameraOriginal != null ||
                        request.displayP3Png || request.protectCatalogOriginal || request.sizedPrecision ||
                        layeredOriginals.isNotEmpty()) {
                        val sourceChanged = when {
                            layeredOriginals.isNotEmpty() ->
                                "The layered 16-bit image changed while preparing export. Bring it from Pro again."
                            recheckHdr -> "The HDR original changed while preparing export. Open the photo again."
                            catalogCameraRaw || recheckCameraOriginal -> "The camera RAW original changed while preparing export. Open the photo again."
                            else -> "The assigned original changed while preparing export. Open the photo again."
                        }
                        openProtectedPhotoDestination(
                            output, requireNotNull(sourceStat), aliasMessage, record,
                            sourceToRecheck = request.source.takeIf {
                                assignedOriginal || recheckHdr || request.sizedPrecision || catalogCameraRaw ||
                                    recheckCameraOriginal || layeredOriginals.isNotEmpty()
                            },
                            sourceChangedMessage = sourceChanged,
                            exactSource = identity.takeIf {
                                recheckHdr || request.sizedPrecision || catalogCameraRaw || recheckCameraOriginal ||
                                    layeredOriginals.isNotEmpty() || assignedOriginal
                            },
                            layeredOriginals = layeredOriginals,
                            hdrInputs = hdrInputs,
                            checkActive = { ensureActive() }
                        )
                    } else {
                        sourceStat?.let { verifyDistinctDestination(output, it, aliasMessage) }
                        journal.copying(record)
                        resolver.openOutputStream(output, "wt")
                    }
                },
                checkActive = { ensureActive() }) { stream ->
                onExportStage?.invoke("Develop and encode started")
                val space = request.tiffColorSpace
                when {
                    request.hdrSdrJpeg -> {
                        val size = (source as RegularHdrLinearSource).writeToneMappedSdrJpeg(
                            stream, request.settings, request.edits, requireNotNull(white), context.cacheDir
                        ) { ensureActive() }
                        outputWidth = size.width
                        outputHeight = size.height
                    }
                    request.sizedPrecision -> {
                        val packet = request.nativeRights?.let(RegularCatalogXmp::writeJpegRights)
                        val size = when {
                            request.hdrPqOutput -> (source as RegularHdrLinearSource).writeSizedHdrPqPng(
                                stream, request.settings, request.edits, context.cacheDir, packet
                            ) { ensureActive() }
                            white != null -> (source as RegularHdrLinearSource).writeSizedToneMappedSdr(
                                stream, request.settings, request.edits, white, context.cacheDir, request.hdrSdrColorSpace,
                                packet
                            ) { ensureActive() }
                            else -> {
                                val target = space ?: if (request.displayP3Png) PrecisionTiff16.ColorSpace.DISPLAY_P3
                                    else PrecisionTiff16.ColorSpace.SRGB
                                source.writeSizedNativeDelivery(stream, request.settings, target,
                                    request.edits, context.cacheDir, packet,
                                    request.sharpenPngOutput || request.sharpenTiffOutput) { ensureActive() }
                            }
                        }
                        outputWidth = size.width
                        outputHeight = size.height
                    }
                    white != null && space != null -> (source as RegularHdrLinearSource).writeToneMappedSdrTiff(
                        stream, request.edits, white, context.cacheDir, space
                    ) { ensureActive() }
                    white != null -> (source as RegularHdrLinearSource).writeToneMappedSdrPng(
                        stream, request.edits, white, context.cacheDir, request.hdrSdrColorSpace
                    ) { ensureActive() }
                    request.hdrPqOutput -> (source as RegularHdrLinearSource).writeHdrPqPng(
                        stream, request.edits, context.cacheDir
                    ) { ensureActive() }
                    request.displayP3Png -> source.writeDevelopedDisplayP3Png(
                        stream, request.edits, context.cacheDir, request.sharpenPngOutput
                    ) { ensureActive() }
                    space != null -> source.writeDevelopedTiff(
                        stream, space, request.edits, context.cacheDir, request.sharpenTiffOutput
                    ) { ensureActive() }
                    else -> source.writeDevelopedPng(
                        stream, request.edits, context.cacheDir, request.sharpenPngOutput
                    ) { ensureActive() }
                }
                onExportStage?.invoke("Develop and encode finished")
                true
            }
            onExportStage?.invoke("Destination write closed")
            val format = when (request.tiffColorSpace) {
                null -> when {
                    request.hdrSdrJpeg -> "Tone-mapped SDR · JPEG · sRGB"
                    request.hdrPqOutput -> "HDR PQ · 16-bit PNG"
                    hdrSdrP3 -> "Tone-mapped SDR · 16-bit PNG · Display P3"
                    white != null -> "Tone-mapped SDR · 16-bit PNG"
                    request.displayP3Png && request.sharpenPngOutput -> "16-bit PNG · Display P3 · sharpened"
                    request.displayP3Png -> "16-bit PNG · Display P3"
                    else -> "16-bit PNG"
                }
                PrecisionTiff16.ColorSpace.SRGB -> "16-bit TIFF · sRGB"
                PrecisionTiff16.ColorSpace.DISPLAY_P3 -> "16-bit TIFF · Display P3"
            }
            val delivery = if (white != null && request.tiffColorSpace != null) "Tone-mapped SDR · $format" else format
            "$outputWidth × $outputHeight · $delivery"
        }

    private fun regularFileStat(descriptor: ParcelFileDescriptor): StructStat? =
        try { Os.fstat(descriptor.fileDescriptor).takeIf { OsConstants.S_ISREG(it.st_mode) } }
        catch (_: ErrnoException) { null }

    private fun refuseHdrInputAlias(target: ExportDocumentIdentity, input: ExportDocumentIdentity) {
        if (target.aliases(input) || target.uri == input.canonical || target.canonical == input.uri) {
            throw IOException("Export cannot overwrite an HDR bracket photo. Choose a different file.")
        }
    }

    // Check every contributing location, including the reference. A restored package has rebound locations.
    private fun verifyHdrWriter(
        target: ExportDocumentIdentity, inputs: List<ExportDocumentIdentity>,
        writer: ParcelFileDescriptor, destination: StructStat, checkActive: () -> Unit
    ) {
        val actual = target.copy(fileKey = destination.st_dev to destination.st_ino)
        var incomplete = false
        for (prior in inputs) {
            checkActive()
            refuseHdrInputAlias(actual, prior)
            val current = inspectExportDocument(resolver, prior.uri)
            checkActive()
            refuseHdrInputAlias(actual, current)
            if (prior.fileKey == null || current.fileKey != prior.fileKey) incomplete = true
        }
        if (target.fileKey != null && target.fileKey != actual.fileKey) {
            throw IOException("The destination changed. Choose a different file.")
        }
        // A session-only bracket may be inaccessible after reopening the frozen merge.
        // Without distinct file identities, only an empty regular writer can be used.
        val finalStat = regularFileStat(writer)
        if (finalStat == null || finalStat.st_dev != destination.st_dev || finalStat.st_ino != destination.st_ino ||
            (incomplete && (destination.st_size != 0L || finalStat.st_size != 0L))) {
            throw IOException("Choose a new empty file to protect the HDR bracket photos.")
        }
        checkActive()
    }

    private fun openProtectedPhotoDestination(
        output: Uri, source: StructStat, aliasMessage: String, record: PendingExport,
        sourceToRecheck: Uri?, sourceChangedMessage: String,
        exactSource: RegularPrecisionSource.Identity?, layeredOriginals: List<ProLayer> = emptyList(),
        exactOrdinarySource: ProMaskSourceRef? = null,
        hdrInputs: List<RegularHdrSource.Input> = emptyList(),
        checkActive: () -> Unit
    ): OutputStream {
        val hdrTarget = if (hdrInputs.isEmpty()) null else inspectExportDocument(resolver, output)
        val bracket = if (hdrTarget == null) emptyList() else hdrInputs.map { input ->
            checkActive()
            val original = inspectExportDocument(resolver, Uri.parse(input.uri))
            checkActive()
            refuseHdrInputAlias(hdrTarget, original)
            original
        }
        // Open without truncation. The descriptor we verify must be the descriptor we write.
        val writer = try {
            resolver.openFileDescriptor(output, "rw")
                ?: throw IOException("The export destination could not be opened.")
        } catch (failure: Exception) {
            if (hdrTarget == null || failure is CancellationException) throw failure
            checkActive()
            throw IOException("Choose a different file that supports reading and writing.", failure)
        }
        try {
            val destination = regularFileStat(writer)
                ?: throw IOException("Choose a regular destination document so the original can be protected.")
            if (source.st_dev == destination.st_dev && source.st_ino == destination.st_ino) {
                throw IOException(aliasMessage)
            }
            if (sourceToRecheck != null) {
                // Reopen the original after staging and check its actual read descriptor.
                val matches = resolver.openAssetFileDescriptor(sourceToRecheck, "r")?.use { original ->
                    val current = regularFileStat(original.parcelFileDescriptor) ?: return@use false
                    if (current.st_dev != source.st_dev || current.st_ino != source.st_ino) return@use false
                    val sha = exactSource?.sha256 ?: exactOrdinarySource?.sha256
                    val byteLength = exactSource?.byteLength ?: exactOrdinarySource?.bytes
                    sha == null || original.createInputStream().use { input ->
                        RegularCatalogSourceBytes.matches(
                            input, sha, requireNotNull(byteLength), ByteArray(32 * 1024), checkActive
                        )
                    }
                } == true
                if (!matches) throw IOException(sourceChangedMessage)
            }
            for (layer in layeredOriginals) {
                checkActive()
                val proof = requireNotNull(layer.precisionPng16).source
                val original = resolver.openAssetFileDescriptor(Uri.parse(layer.uri), "r")
                    ?: throw IOException("A retained 16-bit original is unavailable. Reconnect it in Pro.")
                original.use {
                    val stat = regularFileStat(it.parcelFileDescriptor)
                        ?: throw IOException("A retained 16-bit original is not a readable regular document.")
                    if (stat.st_dev == destination.st_dev && stat.st_ino == destination.st_ino) {
                        throw IOException("Export destination cannot overwrite an original layer.")
                    }
                    val matches = it.createInputStream().use { input ->
                        RegularCatalogSourceBytes.matches(input, proof.sha256, proof.bytes, ByteArray(32 * 1024), checkActive)
                    }
                    if (!matches) throw IOException("A retained 16-bit original changed. Reconnect it in Pro.")
                }
            }
            if (hdrTarget != null) verifyHdrWriter(hdrTarget, bracket, writer, destination, checkActive)
            return startRegularPhotoCopy(writer, record)
        } catch (failure: Throwable) {
            try {
                writer.close()
            } catch (closeFailure: Throwable) {
                failure.addSuppressed(closeFailure)
            }
            throw failure
        }
    }

    private fun <T> readStandalonePngOriginal(
        request: PhotoExportRequest, read: (StructStat, InputStream) -> T
    ): T {
        try {
            val asset = resolver.openAssetFileDescriptor(request.source, "r") ?: throw IOException()
            return asset.use {
                val stat = regularFileStat(it.parcelFileDescriptor) ?: throw IOException()
                it.createInputStream().use { input -> read(stat, input) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val format = if (request.precisionFormat == RegularPrecisionFormat.TIFF16) "TIFF" else "PNG"
            if (failure is RegularPrecisionSource.SourceChanged || failure is RegularTiffSource.SourceChanged) {
                throw IOException("The 16-bit $format original no longer matches the opened photo. Open it again.", failure)
            }
            throw IOException("Cannot verify the 16-bit $format original. Reopen it from a readable regular file.", failure)
        }
    }

    private fun openStandalonePngDestination(
        output: Uri, request: PhotoExportRequest, decoded: StructStat, expected: RegularPrecisionSource.Identity,
        aliasMessage: String, record: PendingExport, checkActive: () -> Unit
    ): OutputStream {
        val unsuitable = "Choose a different destination that supports reading and writing a regular file."
        val sourceKey = decoded.st_dev to decoded.st_ino
        checkActive()
        // A separate read grant is optional. A known alias is enough to refuse, never enough to admit.
        val probe = try {
            resolver.openFileDescriptor(output, "r")?.use(::regularExportFileKey)
        } catch (_: FileNotFoundException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw IOException(unsuitable, failure)
        }
        checkActive()
        if (probe == sourceKey) throw IOException(aliasMessage)

        val writer = try {
            resolver.openFileDescriptor(output, "rw") ?: throw IOException()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw IOException(unsuitable, failure)
        }
        try {
            checkActive()
            val stat = regularFileStat(writer) ?: throw IOException(unsuitable)
            val key = stat.st_dev to stat.st_ino
            if (key == sourceKey) throw IOException(aliasMessage)
            if (probe != null && probe != key) throw IOException(unsuitable)
            try {
                val fd = writer.fileDescriptor
                if (Build.VERSION.SDK_INT >= 30) {
                    val flags = Os.fcntlInt(fd, OsConstants.F_GETFL, 0)
                    if ((flags and OsConstants.O_ACCMODE) != OsConstants.O_RDWR ||
                        (flags and OsConstants.O_APPEND) != 0) throw IOException(unsuitable)
                } else {
                    // API 29 has no public F_GETFL wrapper. Check read access at EOF and ask
                    // the kernel to validate write access without sending bytes or moving the offset.
                    val scratch = ByteArray(1)
                    if (stat.st_size < 0L || Os.pread(fd, scratch, 0, 1, stat.st_size) != 0 ||
                        Os.pwrite(fd, scratch, 0, 0, 0L) != 0) throw IOException(unsuitable)
                }
            } catch (failure: ErrnoException) {
                throw IOException(unsuitable, failure)
            }

            // Opening the writer may itself have rebound the original or changed its bytes.
            readStandalonePngOriginal(request) { current, input ->
                if (current.st_dev != decoded.st_dev || current.st_ino != decoded.st_ino) {
                    throw RegularPrecisionSource.SourceChanged()
                }
                RegularPrecisionSource.verifyOriginal(input, expected, checkActive)
            }
            onExportStage?.invoke("Standalone PNG original and writer verified")
            return startRegularPhotoCopy(writer, record, checkActive)
        } catch (failure: Throwable) {
            try {
                writer.close()
            } catch (closeFailure: Throwable) {
                failure.addSuppressed(closeFailure)
            }
            throw failure
        }
    }

    private fun startRegularPhotoCopy(
        writer: ParcelFileDescriptor, record: PendingExport, checkActive: (() -> Unit)? = null
    ): OutputStream {
        try {
            Os.lseek(writer.fileDescriptor, 0L, OsConstants.SEEK_SET)
        } catch (failure: ErrnoException) {
            if (checkActive == null) throw failure
            throw IOException("Choose a different destination that supports file positioning.", failure)
        }
        checkActive?.invoke()
        journal.copying(record)
        Os.ftruncate(writer.fileDescriptor, 0L)
        return ParcelFileDescriptor.AutoCloseOutputStream(writer)
    }

    private fun openOrdinaryPhotoDestination(
        output: Uri, original: ExportDocumentIdentity, record: PendingExport
    ): OutputStream? {
        val destination = inspectExportDocument(resolver, output)
        val currentOriginal = inspectExportDocument(resolver, original.uri)
        val aliasMessage = "Export destination cannot overwrite the original."
        if (destination.aliases(original) || destination.aliases(currentOriginal)) throw IOException(aliasMessage)

        if (original.fileKey != null || currentOriginal.fileKey != null) {
            // The readable probe is useful for early refusal. Only the actual writer can authorize truncation.
            val writer = try {
                resolver.openFileDescriptor(output, "rw")
            } catch (_: FileNotFoundException) {
                null
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: UnsupportedOperationException) {
                null
            }
            if (writer != null) {
                try {
                    val fileKey = regularExportFileKey(writer)
                    if (fileKey != null) {
                        val actual = destination.copy(fileKey = fileKey)
                        if (actual.aliases(original) || actual.aliases(currentOriginal)) throw IOException(aliasMessage)
                        if (destination.fileKey != null && destination.fileKey != fileKey) {
                            throw IOException("The destination changed before it could be written.")
                        }
                        return startRegularPhotoCopy(writer, record)
                    }
                } catch (failure: Throwable) {
                    runCatching { writer.close() }.exceptionOrNull()?.let(failure::addSuppressed)
                    throw failure
                }
                writer.close()
            }
            if (destination.fileKey != null) {
                throw IOException("Choose a different destination. This file could not be verified before writing.")
            }
        }

        // Stream-only providers may offer no comparable regular file and still support the original output mode.
        journal.copying(record)
        return resolver.openOutputStream(output, "wt")
    }

    private fun verifyDistinctDestination(output: Uri, source: StructStat, message: String) {
        val destination = try {
            resolver.openFileDescriptor(output, "r")?.use(::regularFileStat)
        } catch (_: FileNotFoundException) {
            null // Some document providers expose only the requested write grant.
        } catch (_: SecurityException) {
            null
        } catch (_: ErrnoException) {
            null
        }
        if (destination != null && source.st_dev == destination.st_dev && source.st_ino == destination.st_ino) {
            throw IOException(message)
        }
    }

    private fun requireSupportedDimensions(settings: ExportSettings) {
        val size = settings.customSize ?: return
        require(size.pixels <= customExportPixelLimit) { "Custom dimensions exceed this device's export limit." }
    }

    private suspend fun export(output: Uri, request: PhotoExportRequest, record: PendingExport): String {
        if (!request.sharpenSdrPng && request.sharpenSdrTiff == null) return exportOrdinary(output, request, record)
        return withContext(Dispatchers.IO) {
            val format = if (request.sharpenSdrTiff == null) "PNG" else "TIFF"
            val lease = resolver.openAssetFileDescriptor(request.source, "r")
                ?: throw IOException("The original is unavailable for protected $format export.")
            lease.use { original ->
                val stat = regularFileStat(original.parcelFileDescriptor)
                    ?: throw IOException("Output sharpening needs an original stored as a regular document.")
                exportOrdinary(output, request, record, protectedSource = stat)
            }
        }
    }

    private suspend fun exportOrdinary(
        output: Uri, request: PhotoExportRequest, record: PendingExport,
        protectedSource: StructStat? = null
    ): String = withContext(Dispatchers.Default) {
        requireSupportedDimensions(request.settings)
        var decoded: Bitmap? = null
        var rendered: Bitmap? = null
        var sized: Bitmap? = null
        try {
            val ordinaryOriginal = if (protectedSource == null) withContext(Dispatchers.IO) {
                inspectExportDocument(resolver, request.source)
            } else null
            val metadata = request.jpegMetadata
            val source = when {
                request.sharpenSdrTiff != null -> withContext(Dispatchers.IO) {
                    ProMaskSource.open(context, request.source, ImagePipeline.EXPORT_MAX_EDGE, exportMaxPixels,
                        request.sharpenSdrTiff) { ensureActive() }.bitmap.also { decoded = it }
                }
                metadata != null -> withContext(Dispatchers.IO) {
                    RegularJpegMetadata.decodeVerified(context, request.source, metadata.source,
                        ImagePipeline.EXPORT_MAX_EDGE, exportMaxPixels) { ensureActive() }.also { decoded = it }
                }
                request.catalogIdentity != null ->
                    readCatalogMedia(context, request.source, request.catalogIdentity,
                        ImagePipeline.EXPORT_MAX_EDGE, exportMaxPixels).bitmap
                else -> withContext(Dispatchers.IO) {
                    val proof = RegularPortablePhotoFile.retainedRasterProof(context, request.source)
                    val exact = if (proof == null) {
                        ImagePipeline.decode(resolver, request.source, ImagePipeline.EXPORT_MAX_EDGE, exportMaxPixels)
                    } else {
                        ProMaskSource.open(context, request.source, ImagePipeline.EXPORT_MAX_EDGE,
                            exportMaxPixels, proof) { ensureActive() }.bitmap
                    }
                    exact.also { decoded = it }
                }
            }
            decoded = source
            val full = ImagePipeline.renderWithStickers(source, request.edits, regularStickerBitmaps(context)) {
                ensureActive()
            }
            rendered = full
            val photo = ExportSizing.layout(full, request.settings)
            sized = photo
            withContext(Dispatchers.IO) {
                val openDestination = {
                    val destination = if (protectedSource != null) {
                        openProtectedPhotoDestination(
                            output, protectedSource, "Export destination cannot overwrite the original.", record,
                            sourceToRecheck = request.source,
                            sourceChangedMessage = "The original changed while preparing export. Open the photo again.",
                            exactSource = null,
                            exactOrdinarySource = request.sharpenSdrTiff,
                            checkActive = { ensureActive() }
                        )
                    } else {
                        openOrdinaryPhotoDestination(output, requireNotNull(ordinaryOriginal), record)
                    }
                    if (destination != null && metadata == null && request.settings.format == ImageExportFormat.PNG) {
                        val observe = onRegularPngFirstWrite
                        val stream = if (observe == null) destination else try {
                            RegularPngFirstWriteStream(destination) { length -> observe(record, output, length) }
                        } catch (failure: Throwable) {
                            try {
                                destination.close()
                            } catch (closeFailure: Throwable) {
                                if (closeFailure !== failure) failure.addSuppressed(closeFailure)
                            }
                            throw failure
                        }
                        copyingOrdinaryPng = true
                        stream
                    } else destination
                }
                if (metadata == null) {
                    try {
                        writeStagedImage(context.cacheDir, openDestination = openDestination,
                            checkActive = { ensureActive() }) { stream ->
                            if (request.sharpenSdrPng) {
                                PrecisionPng16.writeSharpenedSdr8(
                                    photo.width, photo.height, stream, photo.hasAlpha(), { ensureActive() }
                                ) { y, row ->
                                    photo.getPixels(row, 0, photo.width, 0, y, photo.width, 1)
                                }
                                true
                            } else if (request.sharpenSdrTiff != null) {
                                ImageExportWriter.writeSharpenedSdrTiff(photo, stream) { ensureActive() }
                                true
                            } else ImageExportWriter.write(photo, request.settings, stream)
                        }
                    } finally {
                        copyingOrdinaryPng = false
                    }
                } else {
                    RegularJpegMetadata.writeStaged(context.cacheDir, photo, request.settings, metadata,
                        openDestination = openDestination, checkActive = { ensureActive() })
                }
            }
            val (width, height) = ImageExportWriter.outputDimensions(photo, request.settings)
            "$width × $height"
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
): PhotoExportController = rememberPhotoExportController(
    journal, restorePending, onExportStage = null, report = report
)

@Composable
internal fun rememberPhotoExportController(
    journal: PendingExportJournal,
    restorePending: Boolean,
    onExportStage: ((String) -> Unit)?,
    report: (String) -> Unit
): PhotoExportController = rememberPhotoExportController(
    journal, restorePending, onExportStage, onCompletion = null, report = report
)

@Composable
internal fun rememberPhotoExportController(
    journal: PendingExportJournal,
    restorePending: Boolean,
    onExportStage: ((String) -> Unit)?,
    onCompletion: ((CompletedPhotoExport) -> Unit)?,
    report: (String) -> Unit
): PhotoExportController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestReport by rememberUpdatedState(report)
    val latestCompletion by rememberUpdatedState(onCompletion)
    val onRegularPngFirstWrite = LocalRegularPngFirstWrite.current
    val owner = remember(context, journal, restorePending) {
        PhotoExportController(context, scope, journal, restorePending, onExportStage, onRegularPngFirstWrite,
            onCompletion = { receipt ->
                val deliver = latestCompletion
                if (deliver != null) deliver(receipt) else latestReport(receipt.message)
            }) {
            latestReport(it)
        }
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
internal fun Tiff16ExportDialog(
    onDismiss: () -> Unit,
    workingProfile: RegularWorkingProfile? = null,
    onProfile: (PrecisionTiff16.ColorSpace, sharpenOutput: Boolean) -> Unit
) {
    var sharpenOutput by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export 16-bit TIFF") },
        text = {
            Column {
                Text("Choose the color profile to embed in the original-size image.")
                workingProfile?.let { Text("Current working profile · " + it.label) }
                TextButton(onClick = { sharpenOutput = !sharpenOutput }) {
                    Text(if (sharpenOutput) "Output sharpening · On" else "Output sharpening · Off")
                }
                TextButton(onClick = { onProfile(PrecisionTiff16.ColorSpace.SRGB, sharpenOutput) }) { Text("sRGB") }
                TextButton(onClick = { onProfile(PrecisionTiff16.ColorSpace.DISPLAY_P3, sharpenOutput) }) { Text("Display P3") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
internal fun PhotoExportDialogs(
    owner: PhotoExportController,
    source: Uri?,
    sourceSize: Pair<Int, Int>?,
    document: EditDocument,
    busy: Boolean,
    @Suppress("UNUSED_PARAMETER") notice: String,
    nativeOwnerId: String? = null,
    catalogIdentity: CatalogMediaIdentity? = null,
    ordinaryOriginalProof: ProMaskSourceRef? = null
) {
    val recovery = owner.pending
    val recoveryId = owner.recoveryId
    if (recoveryId != null && recovery != null && !busy && !owner.inProgress.value) {
        val mount = remember(owner, recoveryId, recovery, nativeOwnerId, source, document) { RecoveryPromptMount() }
        DisposableEffect(mount) {
            mount.active = true
            onDispose { mount.active = false }
        }
        fun takeAction() = mount.active && owner.takeRecoveryAction(recoveryId, recovery)
        val request = remember(recovery) { PhotoExportRequest.decode(recovery) }
        val failure = owner.recoveryFailure(recovery)
        // Retry retains the original request, even when its draft is no longer open.
        val earlier = request != null && !matchesExportPhoto(
            recovery.nativeOwnerId ?: recovery.id, request.source, request.edits, nativeOwnerId, source, document)
        val warning = "Retry uses the photo and edits from the earlier export request."
        key(mount) {
            RecoverableExportDialog(
                request = recovery,
                unavailable = when {
                    request != null -> null
                    recovery.phase == PendingExportPhase.COPYING ||
                        recovery.phase == PendingExportPhase.DESTINATION_UNCERTAIN ->
                        "The previous export recipe could not be restored. " +
                            "The previous destination may contain an incomplete or already finished file."
                    else -> "The previous export recipe could not be restored."
                },
                failure = when {
                    !earlier -> failure
                    failure == null -> warning
                    else -> warning + "\n\n" + failure
                },
                onRetry = { if (request != null && takeAction()) owner.retry(recovery) },
                onDiscard = { if (takeAction()) owner.discard(recovery) },
                onDismiss = { if (takeAction()) owner.hideRecovery() }
            )
        }
    }
    val dialogId = owner.dialogId
    val photo = Triple(source, nativeOwnerId, catalogIdentity)
    val livePhoto by rememberUpdatedState(photo)
    if (dialogId != null) {
        val tiffSource = if (catalogIdentity == null) ordinaryOriginalProof else sourceSize?.let { (width, height) ->
            ProMaskSourceRef(catalogIdentity.sha256, catalogIdentity.byteLength, ProPixelSize(width, height))
        }
        val liveTiffSource by rememberUpdatedState(tiffSource)
        fun ownsDialog() = owner.dialogId === dialogId && livePhoto == photo && liveTiffSource == tiffSource
        var metadata by remember(dialogId, photo) { mutableStateOf<RegularJpegMetadata.Selection?>(null) }
        var editingMetadata by remember(dialogId, photo) { mutableStateOf(false) }
        var sharpenSdrPng by remember(dialogId, photo) { mutableStateOf(false) }
        var sharpenSdrTiff by remember(dialogId, photo, tiffSource) { mutableStateOf(false) }
        var formatMount by remember(dialogId, photo) { mutableStateOf(Any()) }
        val visibleMount = formatMount
        val format = owner.settings.format
        val jpeg = format == ImageExportFormat.JPEG
        val sharpeningAvailable = canSharpenOrdinaryOutput(source)
        fun ownsFormat() = ownsDialog() && formatMount === visibleMount && owner.settings.format == format
        fun ownsForm() = ownsFormat() && !editingMetadata
        if (editingMetadata && source != null && jpeg) {
            RegularJpegMetadataDialog(
                uri = source,
                expected = catalogIdentity?.let { RegularJpegMetadata.Source(it.sha256, it.byteLength) },
                initial = metadata,
                onApply = {
                    if (ownsFormat() && editingMetadata) {
                        metadata = it
                        editingMetadata = false
                    }
                },
                onDismiss = { if (ownsFormat()) editingMetadata = false }
            )
        } else {
            ExportDialog(
                settings = owner.settings,
                onSettings = { next ->
                    if (ownsForm()) {
                        if (next.format != format) formatMount = Any()
                        owner.updateSettings(next)
                    }
                },
                onSave = {
                    if (ownsForm()) {
                        owner.request(source, document, nativeOwnerId, catalogIdentity, metadata.takeIf { jpeg },
                            sharpenSdrPng = sharpenSdrPng && sharpeningAvailable && format == ImageExportFormat.PNG,
                            sharpenSdrTiff = tiffSource.takeIf {
                                sharpenSdrTiff && sharpeningAvailable && format == ImageExportFormat.TIFF
                            })
                    }
                },
                onDismiss = { if (ownsForm()) owner.closeDialog() },
                originalOutput = owner.originalOutput(sourceSize, document),
                customPixelLimit = owner.customExportPixelLimit,
                actionOwner = visibleMount,
                ownsControls = ::ownsForm,
                jpegMetadataControl = if (source == null) null else {
                    {
                        TextButton(onClick = {
                            if (ownsForm()) {
                                formatMount = Any()
                                editingMetadata = true
                            }
                        }) {
                            Text(if (metadata == null) "JPEG metadata…" else "JPEG metadata · Selected")
                        }
                    }
                },
                pngOutputControl = if (!sharpeningAvailable) null else {
                    {
                        TextButton(onClick = {
                            if (ownsForm() && format == ImageExportFormat.PNG) {
                                sharpenSdrPng = !sharpenSdrPng
                            }
                        }) {
                            Text(if (sharpenSdrPng) "Output sharpening · On" else "Output sharpening · Off")
                        }
                    }
                },
                tiffOutputControl = if (!sharpeningAvailable || tiffSource == null) null else {
                    {
                        TextButton(onClick = {
                            if (ownsForm() && format == ImageExportFormat.TIFF) {
                                sharpenSdrTiff = !sharpenSdrTiff
                            }
                        }) {
                            Text(if (sharpenSdrTiff) "Output sharpening · On" else "Output sharpening · Off")
                        }
                    }
                }
            )
        }
    }
}
