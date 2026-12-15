package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.util.AtomicFile
import android.util.JsonReader
import android.util.JsonToken
import androidx.core.util.AtomicFile as ProjectAtomicFile
import java.io.FilterInputStream
import java.io.FilterReader
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Base64
import java.util.UUID

/** Versioned private JSON holding photo URIs and editable layer settings, never source image bytes. */
object ProStore {
    private const val MASK_ANCHOR_VERSION = 5
    private const val EXTENDED_ASPECT_VERSION = 6
    private const val PIXEL_GEOMETRY_VERSION = 7
    private const val LAYER_ID_VERSION = 8
    private const val PAINTED_MASK_VERSION = 9
    private const val LAYER_TREE_VERSION = 10
    private const val COMPOUND_MASK_VERSION = 11
    private const val SAVED_SELECTION_VERSION = 12
    private const val GROUP_MASK_VERSION = 13
    private const val SUBJECT_MASK_VERSION = 14
    private const val EFFECT_STACK_VERSION = 15
    private const val SIZED_CANVAS_VERSION = 16
    private const val AUTHORED_REFINEMENT_VERSION = 17
    private const val CUBIC_PATH_VERSION = 18
    private const val AUTHORED_CLONE_VERSION = 19
    private const val ADVANCED_PRECISION_VERSION = 20
    private const val COLOR_RANGE_VERSION = 21
    private const val FILTER_MASK_VERSION = 22
    private const val PASS_THROUGH_GROUP_VERSION = 23
    private const val AUTHORED_HEAL_VERSION = 24
    private const val LIQUIFY_VERSION = 25
    private const val BRUSH_DYNAMICS_VERSION = 26
    private const val LIQUIFY_MODES_VERSION = 27
    private const val SUBJECT_DEFRINGE_VERSION = 28
    private const val BACKDROP_GRADIENT_VERSION = 29
    private const val BRUSH_TEXTURE_VERSION = 30
    private const val HARMONIC_FILL_VERSION = 31
    private const val IMPORTED_PIXEL_MASK_VERSION = 32
    private const val BRUSH_STYLUS_TILT_VERSION = 33
    private const val MATERIAL_RETEXTURE_VERSION = 34
    private const val COLOR_RANGE_SET_VERSION = 35
    private const val INSET_BEVEL_VERSION = 36
    private const val SUBJECT_OPACITY_VERSION = 37
    private const val LOCAL_TONE_VERSION = 38
    private const val PAINTED_ATTACHMENT_VERSION = 39
    private const val BRUSH_BRISTLES_VERSION = 40
    private const val CUBIC_GRADIENT_VERSION = 41
    private const val LIQUIFY_PULL_VERSION = 42
    private const val SUBJECT_MATTE_REFINEMENT_VERSION = 43
    private const val SEAMLESS_BLEND_VERSION = 44
    private const val VECTOR_PERSPECTIVE_VERSION = 45
    private const val LOCAL_SHARPEN_VERSION = 46
    private const val CONDITIONAL_EFFECT_VERSION = 47
    private const val PAINTED_STROKE_OPACITY_VERSION = 48
    private const val ORIGINAL_IDENTITY_VERSION = 49
    private const val LIQUIFY_REGION_VERSION = 50
    private const val LOCAL_BLUR_VERSION = 51
    private const val ALIGNED_CLONE_VERSION = 52
    private const val CHANNEL_EFFECT_RANGE_VERSION = 53
    private const val GROUP_VISIBILITY_VERSION = 54
    private const val SAVED_COLOR_RANGES_VERSION = 55
    private const val COLOR_RANGE_REFINEMENT_VERSION = 56
    private const val PAINTED_STROKE_PRESSURE_VERSION = 57
    private const val GROUP_STROKE_PRESSURE_VERSION = 58
    private const val LOCAL_GRAIN_VERSION = 59
    private const val FILTER_STROKE_PRESSURE_VERSION = 60
    private const val FILTER_STROKE_OPACITY_VERSION = 61
    private const val DISPLACEMENT_VERSION = 62
    private const val GROUP_EFFECT_VERSION = 63
    private const val GROUP_POINT_EFFECT_VERSION = 64
    private const val GROUP_POINT_RANGE_VERSION = 65
    private const val GROUP_CHANNEL_RANGE_VERSION = 66
    private const val CUBIC_DIFFERENCE_VERSION = 67
    private const val CUBIC_UNION_VERSION = 68
    private const val GROUP_INSET_BEVEL_VERSION = 69
    private const val CUBIC_OVERLAP_VERSION = 70
    private const val PAINTED_STROKE_FLOW_VERSION = 71
    private const val GROUP_FILTER_STROKE_FLOW_VERSION = 72
    private const val GROUP_BEVEL_LIGHT_VERSION = 73
    private const val MATERIAL_REGION_VERSION = 74
    private const val CLONE_STACK_SAMPLING_VERSION = 75
    private const val GROUP_SHADOW_VERSION = 76
    private const val GROUP_PIXEL_BASE_VERSION = 77
    private const val HEAL_STACK_SAMPLING_VERSION = 78
    private const val SELECTION_INVERSION_VERSION = 79
    private const val REFINED_SELECTION_INVERSION_VERSION = 80
    private const val NATIVE_SUBJECT_COVERAGE_VERSION = 81
    private const val CUBIC_BOOLEAN_GRADIENT_VERSION = 82
    private const val LARGE_COLOR_RANGE_VERSION = 83
    private const val LARGE_COLOR_RANGE_REFINEMENT_VERSION = 84
    private const val GROUPED_SAVED_SELECTION_VERSION = 85
    private const val SAVED_SELECTION_COVERAGE_VERSION = 86
    private const val EXTENDED_SELECTION_COVERAGE_VERSION = 87
    private const val FEATHER_SELECTION_COVERAGE_VERSION = 88
    private const val GROW_SHRINK_SELECTION_COVERAGE_VERSION = 89
    private const val PAINTED_LINKED_SELECTION_VERSION = 90
    private const val FILTER_REFINED_RANGE_VERSION = 91
    private const val CUBIC_BOOLEAN_DASH_VERSION = 92
    private const val PHOTO_PERSPECTIVE_VERSION = 93
    private const val MASKED_PHOTO_PERSPECTIVE_VERSION = 94
    private const val GROUP_OUTER_STROKE_VERSION = 95
    private const val CUBIC_MULTI_CONTOUR_BOOLEAN_VERSION = 96
    private const val FIXED_FILTER_RANGE_VERSION = 97
    private const val GROUP_SHADOW_SOFTNESS_VERSION = 98
    private const val ROTATED_FIXED_FILTER_RANGE_VERSION = 99
    private const val MIRRORED_FIXED_FILTER_RANGE_VERSION = 100
    private const val PHOTO_MASK_DENSITY_VERSION = 101
    private const val DISABLED_FILTER_MASK_VERSION = 102
    private const val LINKED_FILTER_RANGE_VERSION = 103
    private const val GROUP_MASK_PLACEMENT_VERSION = 104
    private const val GROUP_MASK_SCALE_VERSION = 105
    private const val GROUP_MASK_ROTATION_VERSION = 106
    private const val HARD_CONTOUR_PHOTO_PERSPECTIVE_VERSION = 107
    private const val CLIPPED_PHOTO_PERSPECTIVE_VERSION = 108
    private const val FEATHERED_PHOTO_PERSPECTIVE_VERSION = 109
    private const val MASKED_CLIPPED_PHOTO_PERSPECTIVE_VERSION = 110
    private const val GROUP_MASK_PHOTO_PERSPECTIVE_VERSION = 111
    private const val VERIFIED_P3_PNG_LAYER_VERSION = 112
    private const val VERIFIED_P3_PNG_LAYER = "verifiedDisplayP3Png16"
    private const val VERIFIED_SRGB_PNG_LAYER_VERSION = 113
    private const val VERIFIED_SRGB_PNG_LAYER = "verifiedSrgbPng16"
    private const val OWNED_AND_GROUP_MASK_PHOTO_PERSPECTIVE_VERSION = 114
    private const val GROUP_FEATHERED_PHOTO_PERSPECTIVE_VERSION = 115
    private const val MANAGED_PNG_LAYER_VERSION = 116
    private const val MANAGED_PNG_LAYER = "verifiedManagedPng16"
    private const val TIFF_LAYER_VERSION = 117
    private const val MIRRORED_LINKED_FILTER_RANGE_VERSION = 118
    private const val VERTICAL_DISPLACEMENT_VERSION = 119
    private const val GROUP_SHADOW_COLOR_VERSION = 120
    private const val GROUP_ELLIPSE_PHOTO_PERSPECTIVE_VERSION = 121
    private const val GROUP_MASK_CANVAS_EXTENT_VERSION = 122
    private const val NESTED_GROUP_PHOTO_PERSPECTIVE_VERSION = 123
    private const val PAINTED_PHOTO_PERSPECTIVE_VERSION = 124
    private const val FIXED_PAINTED_PHOTO_PERSPECTIVE_VERSION = 125
    private const val GROUP_BEVEL_RANGE_VERSION = 126
    private const val GROUP_PAINTED_PHOTO_PERSPECTIVE_VERSION = 127
    private const val EXTENDED_GROUP_PAINTED_PHOTO_PERSPECTIVE_VERSION = 128
    private const val BEVEL_REFINED_MASK_RANGE_VERSION = 129
    private const val GROUP_STROKE_RANGE_VERSION = 130
    private const val LIQUIFY_MATERIAL_PHASE_VERSION = 131
    private const val FROZEN_PAINTED_PERSPECTIVE_VERSION = 132
    private const val GROUP_SHADOW_RANGE_VERSION = 133
    private const val GROUP_FROZEN_MASK_VERSION = 134
    private const val MASKED_GROUP_FROZEN_MASK_VERSION = 135
    private const val GROUP_FILTER_MASK_VERSION = 136
    private const val GROUP_FILTER_PLACEMENT_VERSION = 137
    private const val GROUP_FILTER_SELECTION_VERSION = 138
    private const val GROUP_BEVEL_MASK_VERSION = 139
    private const val GROUP_FREEHAND_MASK_VERSION = 140
    private const val GROUP_FILTER_OPACITY_VERSION = 141
    private const val PHOTO_BEVEL_RANGE_VERSION = 142
    private const val GROUP_STYLE_MASK_VERSION = 143
    private const val ORA_EXTERNAL_TEXT_VERSION = 144
    private const val DISPLACEMENT_RANGE_VERSION = 145
    private const val PSD_COPYRIGHT_VERSION = 146
    private const val ORA_EXTERNAL_TEXT = "oraExternalText"
    private const val MAX_ORA_EXTERNAL_TEXT_BASE64 = 349_528
    private const val PSD_COPYRIGHT = "psdCopyright"
    private const val MAX_PSD_COPYRIGHT_NAME_BASE64 = 340
    private const val TIFF_LAYER = "verifiedTiff16Source"
    private const val FIXED_FILTER_RANGE_ATTACHMENT = "fixedRangeAttachment"
    private const val FIXED_FILTER_RANGE_MIRRORED = "fixedRangeMirrored"
    private const val COLOR_RANGE_REFINEMENT = "colorRangeRefinement"
    private const val ORIGINAL_IDENTITY = "originalIdentity"
    private const val BACKDROP_GRADIENT = "backdropGradient"
    private const val AUTHORED_HEAL = "authoredHeal"
    private const val GROUP_COMPOSITING = "compositing"
    private const val GROUP_VISIBILITY = "visible"
    private const val GROUP_EFFECT = "groupEffect"
    private const val GROUP_POINT_EFFECT_STACK = "groupEffectStack"
    private const val GROUP_FILTER_MASK = "groupFilterMask"
    private const val FILTER_MASK = "filterMask"
    private const val EFFECT_RECORD_VERSION = 1
    private const val BEVEL_EFFECT_RECORD_VERSION = 2
    private const val CONDITIONAL_EFFECT_RECORD_VERSION = 3
    private const val CHANNEL_EFFECT_RANGE_RECORD_VERSION = 4
    private const val DISPLACEMENT_EFFECT_RECORD_VERSION = 5
    private const val BRIGHTNESS_RANGE = "brightnessRange"
    private const val RANGE_CHANNEL = "channel"
    private const val INSET_BEVEL = "INSET_BEVEL"
    private const val GROUP_INSET_BEVEL = "GROUP_INSET_BEVEL"
    private const val GROUP_SHADOW = "GROUP_OFFSET_SHADOW"
    private const val GROUP_SHADOW_SOFTNESS = "shadowSoftness"
    private const val GROUP_SHADOW_COLOR = "shadowColor"
    private const val GROUP_OUTER_STROKE = "GROUP_OUTER_STROKE"
    private const val GROUP_STROKE_COLOR = "strokeColor"
    private const val GROUP_BEVEL_LIGHT = "bevelLight"
    private const val BEVEL_SOURCE = "bevelSource"
    private const val DISPLACEMENT = "DISPLACEMENT"
    private const val DISPLACEMENT_SOURCE = "displacementSource"
    private const val DISPLACEMENT_AXIS = "axis"
    private const val EFFECT_STACK = "effectStack"
    private const val SAVED_SELECTIONS = "savedSelections"
    private const val COMPOUND_MASK = "compoundMask"
    private const val LAYER_TREE = "layerTree"
    private const val PAINTED_MASK = "paintedMask"
    private const val LINKED_SELECTION = "linkedSelection"
    private const val LAYER_ID = "layerId"
    private const val LEGACY_ASPECT_MIN = .1f
    private const val LEGACY_ASPECT_MAX = 10f
    private const val MAX_BYTES = 3_000_000
    // A named save can carry one bounded document and one bounded reset baseline.
    private const val MAX_PROJECT_BYTES = MAX_BYTES * 2 + 512
    private const val RESET_DOCUMENT = "resetDocument"
    private const val MAX_SAVED = 12
    private const val DIR = "gz_pro_projects"
    private val whitespace = Regex("\\s+")
    internal class ProjectTooLarge : IllegalArgumentException()

    private fun projectReadLimit(): Long =
        (Runtime.getRuntime().maxMemory() / 8L).coerceAtMost(MAX_PROJECT_BYTES.toLong())

    private fun ProPixelSize.toJson(): JSONObject = JSONObject().put("width", width).put("height", height)

    private fun ProCanvasSetup.toJson(): JSONObject = JSONObject()
        .put("aspect", aspect.name).put("background", background.name).apply {
            sourceAspectRatio?.let { put("sourceAspectRatio", it.toDouble()) }
            canvasSize?.let { put("canvasSize", it.toJson()) }
        }

    private fun JSONObject.canvasSetup(): ProCanvasSetup? = optJSONObject("sourceCanvasSetup")?.let {
        ProCanvasSetup(value(it.getString("aspect"), ProAspect.SQUARE),
            value(it.getString("background"), ProBackground.WHITE),
            if (it.has("sourceAspectRatio")) it.getDouble("sourceAspectRatio").toFloat().also { v ->
                require(ProMath.validSourceAspect(v))
            } else null, it.pixelSize("canvasSize"))
    }

    private fun JSONObject.pixelSize(key: String): ProPixelSize? = optJSONObject(key)?.let {
        ProPixelSize(it.getInt("width"), it.getInt("height"))
    }

    private fun JSONObject.readOraExternalText(version: Int): ProOraExternalText? {
        if (!has(ORA_EXTERNAL_TEXT)) {
            require(version != ORA_EXTERNAL_TEXT_VERSION)
            return null
        }
        require(version >= ORA_EXTERNAL_TEXT_VERSION)
        val record = get(ORA_EXTERNAL_TEXT) as JSONObject
        require(record.length() == 2 && (record.get("path") as String) == ProOraExternalText.PATH)
        val encoded = record.get("bytes") as String
        require(encoded.length <= MAX_ORA_EXTERNAL_TEXT_BASE64)
        val bytes = Base64.getDecoder().decode(encoded)
        require(bytes.size <= ProOraExternalText.MAX_BYTES &&
            Base64.getEncoder().encodeToString(bytes) == encoded)
        return ProOraExternalText.fromBytes(bytes)
    }

    private fun JSONObject.readPsdCopyright(version: Int): ProPsdCopyright? {
        if (!has(PSD_COPYRIGHT)) {
            require(version != PSD_COPYRIGHT_VERSION)
            return null
        }
        require(version >= PSD_COPYRIGHT_VERSION)
        val record = get(PSD_COPYRIGHT) as JSONObject
        require(record.length() == 2)
        val encoded = record.get("name") as String
        val copyrighted = record.get("copyrighted") as Boolean
        require(encoded.length <= MAX_PSD_COPYRIGHT_NAME_BASE64)
        val name = Base64.getDecoder().decode(encoded)
        require(name.size <= ProPsdCopyright.MAX_NAME_BYTES &&
            Base64.getEncoder().encodeToString(name) == encoded)
        return ProPsdCopyright.fromBytes(name, copyrighted)
    }

    private fun ProPaintedMask.toJson(checkActive: () -> Unit): JSONObject = JSONObject()
        .put("id", id).put("layer", layerId).put("placement", placementId).put("enabled", enabled)
        .put("source", source.size.toJson().put("sha256", source.sha256).put("bytes", source.bytes))
        .put("strokes", ProMaskStrokeCodec.encode(coverage, allowOpacity = true, allowPressure = true, allowFlow = true))
        .apply {
            subject?.let { put(ProSubjectMatteCodec.FIELD, ProSubjectMatteCodec.encode(it, checkActive)) }
            colorRange?.let { put(ProColorRangeCodec.FIELD, ProColorRangeCodec.encode(it)) }
            importedPixelMask?.let { put(ProImportedPixelMaskCodec.FIELD, ProImportedPixelMaskCodec.encode(it)) }
            attachment?.let {
                put(ProPaintedMaskAttachmentCodec.FIELD,
                    ProPaintedMaskAttachmentCodec.encode(it, allowFixedPerspective = true))
            }
            linkedSelection?.let { put(LINKED_SELECTION, ProCompoundMaskCodec.encode(it)) }
            if (density != 255) put("density", density)
            colorRangeRefinement?.let { put(COLOR_RANGE_REFINEMENT, it.toJson()) }
        }

    private fun ProColorRangeRefinement.toJson(): JSONObject =
        JSONObject().put("operation", operation.name).put("radiusPx", radiusPx)

    private fun exactInteger(value: Any, allowed: LongRange): Long {
        val number = value as Number
        val integer = number.toLong()
        require(integer in allowed && number.toDouble() == integer.toDouble())
        return integer
    }

    private fun unitFraction(value: Any): Float {
        val number = (value as Number).toDouble()
        require(number in 0.0..1.0)
        return number.toFloat()
    }

    private fun JSONObject.readPaintedSourceSize(): ProPixelSize {
        val allowed = 1L..Int.MAX_VALUE.toLong()
        return ProPixelSize(
            exactInteger(get("width"), allowed).toInt(),
            exactInteger(get("height"), allowed).toInt()
        )
    }

    /** Reserve native record limits before creating any typed stroke or point lists. */
    private fun validateMaskBudgets(layers: JSONArray, roots: JSONArray?, version: Int): Long {
        if (version < PAINTED_MASK_VERSION) return 0L
        var paintPoints = 0
        var vectorOperations = 0
        var vectorPoints = 0
        var subjectSamples = 0L
        var legacySubjectSamples = 0L
        var hasNativeSubjectCoverage = false
        var hasSubjectDefringe = false
        var hasSubjectOpacity = false
        var hasSubjectMatteRefinement = false
        var hasAttachment = false
        var hasStrokeOpacity = false
        var hasStrokePressure = false
        var hasStrokeFlow = false
        var hasGroupStrokePressure = false
        var hasFilterStrokePressure = false
        var hasFilterStrokeOpacity = false
        var hasGroupOrFilterFlow = false
        val allowLargeColorRange = version >= LARGE_COLOR_RANGE_VERSION
        val maxSampledPixels = if (allowLargeColorRange) ProColorRangeMask.MAX_DOCUMENT_PIXELS
            else ProColorRangeMask.LEGACY_MAX_DOCUMENT_PIXELS
        var sampledPixels = 0L
        var hasColorRangeSetOperations = false
        var hasColorRangeRefinement = false
        var hasLargeColorRangeRefinement = false
        var importedSamples = 0L
        var hasLinkedSelection = false
        var hasFilterRefinedRange = false

        fun countColorRange(mask: JSONObject, size: ProPixelSize) {
            val sampled = mask.getJSONObject(ProColorRangeCodec.FIELD)
            sampledPixels += ProColorRangeCodec.validateBudget(sampled, size,
                allowSetOperations = version >= COLOR_RANGE_SET_VERSION,
                allowLargeSource = allowLargeColorRange)
            hasColorRangeSetOperations = hasColorRangeSetOperations || ProColorRangeCodec.hasSetOperations(sampled)
            require(sampledPixels <= maxSampledPixels)
        }

        fun countPaint(
            strokes: JSONArray, strict: Boolean, allowOpacity: Boolean = false,
            allowPressure: Boolean = false, allowFlow: Boolean = false
        ) {
            paintPoints += ProMaskStrokeCodec.validateBudget(strokes, strict, allowOpacity, allowPressure, allowFlow)
            require(paintPoints <= ProMath.MAX_PAINTED_POINTS)
        }

        fun countVector(mask: JSONObject) {
            val operations = mask.getJSONArray("operations")
            val budget = ProCompoundMaskCodec.validateOperationBudget(
                operations, allowInversion = version >= SELECTION_INVERSION_VERSION,
                allowRefinedInversion = version >= REFINED_SELECTION_INVERSION_VERSION,
                allowGroup = version >= GROUPED_SAVED_SELECTION_VERSION,
                allowCoverage = version >= SAVED_SELECTION_COVERAGE_VERSION,
                allowExtendedCoverage = version >= EXTENDED_SELECTION_COVERAGE_VERSION,
                allowCoverageFeather = version >= FEATHER_SELECTION_COVERAGE_VERSION,
                allowCoverageGrowShrink = version >= GROW_SHRINK_SELECTION_COVERAGE_VERSION)
            vectorOperations += budget.operations
            vectorPoints += budget.lassoPoints
            require(vectorOperations <= ProMath.MAX_COMPOUND_OPERATIONS && vectorPoints <= ProMath.MAX_COMPOUND_POINTS)
        }

        for (index in 0 until layers.length()) {
            val layer = layers.getJSONObject(index)
            if (layer.has(PAINTED_MASK)) {
                val mask = layer.getJSONObject(PAINTED_MASK)
                if (mask.has("density")) {
                    require(version >= PHOTO_MASK_DENSITY_VERSION && layer.get("kind") == ProLayerKind.IMAGE.name)
                    mask.readPhotoMaskDensity()
                }
                val strokes = mask.getJSONArray("strokes")
                countPaint(strokes, strict = mask.has(LINKED_SELECTION), allowOpacity = version >= PAINTED_STROKE_OPACITY_VERSION,
                    allowPressure = version >= PAINTED_STROKE_PRESSURE_VERSION,
                    allowFlow = version >= PAINTED_STROKE_FLOW_VERSION)
                if (ProMaskStrokeCodec.hasFlow(strokes)) {
                    require(layer.get("kind") == ProLayerKind.IMAGE.name)
                    hasStrokeFlow = true
                }
                if (ProMaskStrokeCodec.hasPressure(strokes)) {
                    require(layer.get("kind") == ProLayerKind.IMAGE.name)
                    hasStrokePressure = true
                }
                if (ProMaskStrokeCodec.hasOpacity(strokes)) {
                    require(layer.get("kind") == ProLayerKind.IMAGE.name)
                    hasStrokeOpacity = true
                }
                if (mask.has(ProPaintedMaskAttachmentCodec.FIELD)) {
                    require(version >= PAINTED_ATTACHMENT_VERSION && layer.get("kind") == ProLayerKind.IMAGE.name)
                    mask.readPaintedMaskAttachment(version)
                    hasAttachment = true
                }
                if (mask.has(LINKED_SELECTION)) {
                    require(version >= PAINTED_LINKED_SELECTION_VERSION && !layer.has(COMPOUND_MASK))
                    val attachmentFields = if (mask.has(ProPaintedMaskAttachmentCodec.FIELD)) 1 else 0
                    val densityFields = if (mask.has("density")) 1 else 0
                    require(mask.length() == 7 + attachmentFields + densityFields)
                    val source = mask.readPaintedSource()
                    require(layer.get("kind") == ProLayerKind.IMAGE.name && layer.get(LAYER_ID) == mask.get("layer"))
                    require(layer.getJSONObject("sourcePlacement").get("id") == mask.get("placement") &&
                        layer.getJSONObject("sourceSize").readPaintedSourceSize() == source.size)
                    countVector(mask.getJSONObject(LINKED_SELECTION))
                    hasLinkedSelection = true
                }
                if (mask.has(ProSubjectMatteCodec.FIELD)) {
                    require(version >= SUBJECT_MASK_VERSION)
                    val source = mask.readPaintedSource()
                    val basis = ProSubjectBasis(mask.get("layer") as String, mask.get("placement") as String, source)
                    require(layer.get("kind") == ProLayerKind.IMAGE.name && layer.get(LAYER_ID) == basis.layerId)
                    require(layer.getJSONObject("sourcePlacement").get("id") == basis.placementId &&
                        layer.getJSONObject("sourceSize").readPaintedSourceSize() == source.size)
                    val subject = mask.getJSONObject(ProSubjectMatteCodec.FIELD)
                    val samples = ProSubjectMatteCodec.validateBudget(subject, basis,
                        allowDefringe = version >= SUBJECT_DEFRINGE_VERSION,
                        allowOpacity = version >= SUBJECT_OPACITY_VERSION,
                        allowRefinement = version >= SUBJECT_MATTE_REFINEMENT_VERSION,
                        allowExtendedCoverage = version >= NATIVE_SUBJECT_COVERAGE_VERSION)
                    val extended = ProSubjectMatteCodec.hasExtendedCoverage(subject)
                    hasNativeSubjectCoverage = hasNativeSubjectCoverage || extended
                    subjectSamples += samples
                    if (!extended) legacySubjectSamples += samples
                    require(legacySubjectSamples <= ProMath.MAX_SUBJECT_SAMPLES &&
                        subjectSamples <= ProSubjectNativeWire.MAX_PIXELS)
                    hasSubjectDefringe = hasSubjectDefringe || ProSubjectMatteCodec.hasDefringe(subject)
                    hasSubjectOpacity = hasSubjectOpacity || ProSubjectMatteCodec.hasOpacity(subject)
                    hasSubjectMatteRefinement = hasSubjectMatteRefinement || ProSubjectMatteCodec.hasRefinement(subject)
                }
                if (mask.has(ProColorRangeCodec.FIELD)) {
                    require(version >= COLOR_RANGE_VERSION && !mask.has(ProSubjectMatteCodec.FIELD))
                    val source = mask.readPaintedSource()
                    require(layer.get("kind") == ProLayerKind.IMAGE.name && layer.get(LAYER_ID) == mask.get("layer"))
                    require(layer.getJSONObject("sourcePlacement").get("id") == mask.get("placement") &&
                        layer.getJSONObject("sourceSize").readPaintedSourceSize() == source.size)
                    countColorRange(mask, source.size)
                }
                if (mask.has(COLOR_RANGE_REFINEMENT)) {
                    val size = mask.readPaintedSource().size
                    require(version >= COLOR_RANGE_REFINEMENT_VERSION && mask.has(ProColorRangeCodec.FIELD) &&
                        ProColorRangeRefinement.supports(size,
                            allowLargeSource = version >= LARGE_COLOR_RANGE_REFINEMENT_VERSION))
                    mask.getJSONObject(COLOR_RANGE_REFINEMENT).readColorRangeRefinement()
                    hasColorRangeRefinement = true
                    hasLargeColorRangeRefinement = hasLargeColorRangeRefinement ||
                        size.pixelCount > ProColorRangeRefinement.LEGACY_MAX_SOURCE_PIXELS
                }
                if (mask.has(ProImportedPixelMaskCodec.FIELD)) {
                    require(version >= IMPORTED_PIXEL_MASK_VERSION && !mask.has(ProSubjectMatteCodec.FIELD) &&
                        !mask.has(ProColorRangeCodec.FIELD))
                    val source = mask.readPaintedSource()
                    require(layer.get("kind") == ProLayerKind.IMAGE.name && layer.get(LAYER_ID) == mask.get("layer"))
                    require(layer.getJSONObject("sourcePlacement").get("id") == mask.get("placement") &&
                        layer.getJSONObject("sourceSize").readPaintedSourceSize() == source.size)
                    importedSamples += ProImportedPixelMaskCodec.validateBudget(
                        mask.getJSONObject(ProImportedPixelMaskCodec.FIELD), source.size)
                    require(importedSamples <= ProImportedPixelMask.MAX_DOCUMENT_SAMPLES)
                }
            }
            layer.optJSONObject(EFFECT_STACK)?.getJSONArray("instances")?.let { instances ->
                for (position in 0 until instances.length()) {
                    val effect = instances.getJSONObject(position)
                    if (effect.has(FILTER_MASK)) {
                        val mask = effect.getJSONObject(FILTER_MASK)
                        if (mask.has(ProColorRangeCodec.FIELD)) {
                            countColorRange(mask, mask.readPaintedSource().size)
                            mask.getJSONObject(COLOR_RANGE_REFINEMENT).readColorRangeRefinement()
                            hasFilterRefinedRange = true
                        }
                        val strokes = mask.getJSONArray("strokes")
                        countPaint(strokes, strict = true, allowOpacity = version >= FILTER_STROKE_OPACITY_VERSION,
                            allowPressure = version >= FILTER_STROKE_PRESSURE_VERSION,
                            allowFlow = version >= GROUP_FILTER_STROKE_FLOW_VERSION)
                        hasGroupOrFilterFlow = hasGroupOrFilterFlow || ProMaskStrokeCodec.hasFlow(strokes)
                        hasFilterStrokePressure = hasFilterStrokePressure || ProMaskStrokeCodec.hasPressure(strokes)
                        hasFilterStrokeOpacity = hasFilterStrokeOpacity || ProMaskStrokeCodec.hasOpacity(strokes)
                    }
                }
            }
            if (version >= COMPOUND_MASK_VERSION && layer.has(COMPOUND_MASK)) {
                countVector(layer.getJSONObject(COMPOUND_MASK))
            }
        }

        if (version == FILTER_REFINED_RANGE_VERSION) require(hasFilterRefinedRange)
        if (version == PAINTED_LINKED_SELECTION_VERSION) require(hasLinkedSelection)
        if (version == SUBJECT_MASK_VERSION) require(subjectSamples > 0)
        if (version == SUBJECT_DEFRINGE_VERSION) require(hasSubjectDefringe)
        if (version == SUBJECT_OPACITY_VERSION) require(hasSubjectOpacity)
        if (version == SUBJECT_MATTE_REFINEMENT_VERSION) require(hasSubjectMatteRefinement)
        if (version == NATIVE_SUBJECT_COVERAGE_VERSION) require(hasNativeSubjectCoverage)
        if (version == PAINTED_ATTACHMENT_VERSION) require(hasAttachment)
        if (version == PAINTED_STROKE_OPACITY_VERSION) require(hasStrokeOpacity)
        if (version == PAINTED_STROKE_PRESSURE_VERSION) require(hasStrokePressure)
        if (version == PAINTED_STROKE_FLOW_VERSION) require(hasStrokeFlow)
        if (version == COLOR_RANGE_VERSION) require(sampledPixels > 0L)
        if (version == COLOR_RANGE_SET_VERSION) require(hasColorRangeSetOperations)
        if (version == COLOR_RANGE_REFINEMENT_VERSION) require(hasColorRangeRefinement)
        if (version == LARGE_COLOR_RANGE_REFINEMENT_VERSION) require(hasLargeColorRangeRefinement)
        if (version == IMPORTED_PIXEL_MASK_VERSION) require(importedSamples > 0L)
        var importedGroupSamples = 0L
        fun countGroupMasks(nodes: JSONArray, depth: Int) {
            require(depth <= ProLayerTree.MAX_GROUP_DEPTH + 1 &&
                nodes.length() <= ProLayerTree.MAX_LAYERS + ProLayerTree.MAX_GROUPS)
            for (index in 0 until nodes.length()) {
                val node = nodes.getJSONObject(index)
                if (node.optString("kind") != "group") continue
                if (node.has("mask")) {
                    val mask = node.getJSONObject("mask")
                    val strokes = mask.getJSONArray("strokes")
                    countPaint(strokes, strict = true, allowPressure = version >= GROUP_STROKE_PRESSURE_VERSION,
                        allowFlow = version >= GROUP_FILTER_STROKE_FLOW_VERSION)
                    hasGroupOrFilterFlow = hasGroupOrFilterFlow || ProMaskStrokeCodec.hasFlow(strokes)
                    hasGroupStrokePressure = hasGroupStrokePressure || ProMaskStrokeCodec.hasPressure(strokes)
                    if (mask.has("operations")) countVector(mask)
                    importedGroupSamples += ProGroupMaskCodec.pixelBaseBudget(mask, version >= GROUP_PIXEL_BASE_VERSION,
                        allowPlacement = version >= GROUP_MASK_PLACEMENT_VERSION,
                        allowScale = version >= GROUP_MASK_SCALE_VERSION,
                        allowRotation = version >= GROUP_MASK_ROTATION_VERSION,
                        allowCanvasExtent = version >= GROUP_MASK_CANVAS_EXTENT_VERSION)
                    require(importedSamples + importedGroupSamples <= ProImportedPixelMask.MAX_DOCUMENT_SAMPLES)
                }
                if (node.has(GROUP_POINT_EFFECT_STACK)) {
                    val instances = node.getJSONObject(GROUP_POINT_EFFECT_STACK).getJSONArray("instances")
                    require(instances.length() in 1..ProEffectStack.MAX_EFFECTS)
                    for (effectIndex in 0 until instances.length()) {
                        val effect = instances.getJSONObject(effectIndex)
                        if (!effect.has(GROUP_FILTER_MASK)) continue
                        require(version >= GROUP_FILTER_MASK_VERSION)
                        val mask = effect.getJSONObject(GROUP_FILTER_MASK)
                        // Reserve the shared point budget before typed paint allocation.
                        // Vector bases share the same whole-document budget as composition masks.
                        mask.requireGroupFilterMaskFields(version)
                        require(mask.get("group") == node.get("id"))
                        if (mask.has("operations")) countVector(mask)
                        countPaint(mask.getJSONArray("strokes"), strict = true,
                            allowOpacity = version >= GROUP_FILTER_OPACITY_VERSION && mask.has("effect"),
                            allowPressure = true, allowFlow = true)
                    }
                }
                countGroupMasks(node.getJSONArray("children"), depth + 1)
            }
        }
        if (version >= GROUP_MASK_VERSION && roots != null) countGroupMasks(roots, 1)
        if (version == GROUP_PIXEL_BASE_VERSION) require(importedGroupSamples > 0)
        if (version == GROUP_STROKE_PRESSURE_VERSION) require(hasGroupStrokePressure)
        if (version == FILTER_STROKE_PRESSURE_VERSION) require(hasFilterStrokePressure)
        if (version == FILTER_STROKE_OPACITY_VERSION) require(hasFilterStrokeOpacity)
        if (version == GROUP_FILTER_STROKE_FLOW_VERSION) require(hasGroupOrFilterFlow)
        return sampledPixels
    }

    private val ProEffectStack.hasChannelRange: Boolean get() =
        effects.any { effect -> effect.brightnessRange?.channel?.let { it != ProEffectRangeChannel.BRIGHTNESS } == true }

    private fun ProEffectStack.toNativeJson(): JSONObject = JSONObject()
        .put("version", when {
            effects.any { it.displacement != null } -> DISPLACEMENT_EFFECT_RECORD_VERSION
            hasChannelRange -> CHANNEL_EFFECT_RANGE_RECORD_VERSION
            effects.any { it.brightnessRange != null } -> CONDITIONAL_EFFECT_RECORD_VERSION
            effects.any { it.insetBevel != null } -> BEVEL_EFFECT_RECORD_VERSION
            else -> EFFECT_RECORD_VERSION
        })
        .put("owner", owner.id).put("scope", owner.scope.name)
        .put("instances", JSONArray().also { encoded ->
            for (effect in effects) {
                encoded.put(effect.toNativeEffectHeader().apply {
                        effect.paintedMask?.let { put(FILTER_MASK, it.toNativeJson()) }
                        effect.brightnessRange?.let { put(BRIGHTNESS_RANGE, it.toNativeJson()) }
                        effect.insetBevel?.let { put(BEVEL_SOURCE, spatialEffectSource(it.placementId, it.source)) }
                        effect.displacement?.let {
                            val source = spatialEffectSource(it.placementId, it.source)
                            if (it.axis == ProDisplacementAxis.VERTICAL) source.put(DISPLACEMENT_AXIS, it.axis.name)
                            put(DISPLACEMENT_SOURCE, source)
                        }
                    })
            }
        })

    private fun ProEffectInstance.toNativeEffectHeader(): JSONObject = JSONObject().put("id", id)
        .put("kind", when {
            displacement != null -> DISPLACEMENT
            insetBevel != null -> INSET_BEVEL
            groupInsetBevel -> GROUP_INSET_BEVEL
            groupShadow -> GROUP_SHADOW
            groupOuterStroke != null -> GROUP_OUTER_STROKE
            else -> kind.name
        })
        .put("amountBits", amount.toBits()).put("strength", strength).put("enabled", enabled)

    private fun ProEffectBrightnessRange.toNativeJson(): JSONObject =
        JSONObject().put("minimum", minimum).put("maximum", maximum).put("softness", softness).apply {
            if (channel != ProEffectRangeChannel.BRIGHTNESS) put(RANGE_CHANNEL, channel.name)
        }

    private val ProEffectStack.hasPointRange: Boolean get() = effects.any { it.brightnessRange != null }
    private val ProEffectStack.hasGroupInsetBevel: Boolean get() = effects.any { it.groupInsetBevel }
    private val ProEffectStack.hasGroupBevelMask: Boolean
        get() = effects.any { it.groupInsetBevel && it.groupMask != null }
    private val ProEffectStack.hasGroupStyleMask: Boolean
        get() = effects.any {
            it.groupMask != null && (it.groupShadow || it.groupOuterStroke != null)
        }
    private val ProEffectStack.hasGroupBevelRange: Boolean
        get() = effects.any { it.groupInsetBevel && it.brightnessRange != null }
    private val ProEffectStack.hasGroupShadow: Boolean get() = effects.any { it.groupShadow }
    private val ProEffectStack.hasSoftGroupShadow: Boolean get() = effects.any { it.groupShadowSoftness > 0 }
    private val ProEffectStack.hasColoredGroupShadow: Boolean
        get() = effects.any { it.groupShadowColor != ProGroupStrokeColor.BLACK }
    private val ProEffectStack.hasGroupShadowRange: Boolean
        get() = effects.any { it.groupShadow && it.brightnessRange != null }
    private val ProEffectStack.hasGroupOuterStroke: Boolean get() = effects.any { it.groupOuterStroke != null }
    private val ProEffectStack.hasGroupStrokeRange: Boolean
        get() = effects.any { it.groupOuterStroke != null && it.brightnessRange != null }

    private val ProEffectStack.hasGroupBevelLight: Boolean get() =
        effects.any { it.groupBevelLight != ProGroupBevelLight.UPPER_LEFT }

    private fun ProEffectStack.legacyGroupInvert(): ProEffectInstance? = effects.singleOrNull()?.takeIf {
        it.kind == ProPixelEffect.INVERT && it.amount == .5f && it.strength == 255 && it.brightnessRange == null &&
            it.maskId == null && it.paintedMask == null && it.groupMask == null
    }

    private fun spatialEffectSource(placement: String, source: ProMaskSourceRef): JSONObject = JSONObject()
        .put("placement", placement).put("source", source.size.toJson().put("sha256", source.sha256)
            .put("bytes", source.bytes))

    private fun ProPaintedEffectMask.toNativeJson(): JSONObject = JSONObject()
        .put("id", id).put("effect", effectId).put("layer", layerId).put("placement", placementId)
        .put("source", source.size.toJson().put("sha256", source.sha256).put("bytes", source.bytes))
        .put("strokes", ProMaskStrokeCodec.encode(coverage, allowOpacity = true, allowPressure = true, allowFlow = true))
        .apply {
            if (!enabled) put("enabled", false)
            refinedRange?.let {
                put(ProColorRangeCodec.FIELD, ProColorRangeCodec.encode(it.selection))
                put(COLOR_RANGE_REFINEMENT, it.refinement.toJson())
                it.fixedAttachment?.let { attachment ->
                    put(FIXED_FILTER_RANGE_ATTACHMENT, ProPaintedMaskAttachmentCodec.encode(attachment))
                    if (it.fixedBaseMirrored) put(FIXED_FILTER_RANGE_MIRRORED, true)
                }
            }
        }

    private fun effectAmount(record: JSONObject): Float {
        val bits = exactInteger(record.get("amountBits"), Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong())
        return Float.fromBits(bits.toInt()).also { require(it in 0f..1f) }
    }

    private fun JSONObject.readBrightnessRange(allowChannel: Boolean): ProEffectBrightnessRange {
        val fields = setOf("minimum", "maximum", "softness")
        val channel = if (has(RANGE_CHANNEL)) {
            require(allowChannel && keys().asSequence().toSet() == fields + RANGE_CHANNEL)
            ProEffectRangeChannel.valueOf(get(RANGE_CHANNEL) as String).also {
                require(it != ProEffectRangeChannel.BRIGHTNESS)
            }
        } else {
            require(keys().asSequence().toSet() == fields)
            ProEffectRangeChannel.BRIGHTNESS
        }
        return ProEffectBrightnessRange(
            exactInteger(get("minimum"), 0L..254L).toInt(),
            exactInteger(get("maximum"), 1L..255L).toInt(),
            exactInteger(get("softness"), 0L..ProEffectBrightnessRange.MAX_SOFTNESS.toLong()).toInt(),
            channel
        )
    }

    private fun validateEffectBudget(layers: JSONArray, version: Int): MutableSet<String> {
        val ids = mutableSetOf<String>()
        val masks = mutableSetOf<String>()
        var hasBevel = false
        var hasBrightness = false
        var hasChannelRange = false
        var hasDisplacement = false
        var hasVerticalDisplacement = false
        var hasFixedRange = false
        var hasLinkedRange = false
        var hasBevelMaskRange = false
        var hasPhotoBevelRange = false
        var hasDisplacementRange = false
        for (index in 0 until layers.length()) {
            val layer = layers.getJSONObject(index)
            if (!layer.has(EFFECT_STACK)) continue
            require(version == EFFECT_STACK_VERSION || version >= AUTHORED_REFINEMENT_VERSION)
            val stack = layer.getJSONObject(EFFECT_STACK)
            require(stack.length() == 4)
            val recordVersion = exactInteger(stack.get("version"),
                EFFECT_RECORD_VERSION.toLong()..DISPLACEMENT_EFFECT_RECORD_VERSION.toLong()).toInt()
            if (recordVersion >= BEVEL_EFFECT_RECORD_VERSION) require(version >= INSET_BEVEL_VERSION)
            if (recordVersion >= CONDITIONAL_EFFECT_RECORD_VERSION) require(version >= CONDITIONAL_EFFECT_VERSION)
            if (recordVersion >= CHANNEL_EFFECT_RANGE_RECORD_VERSION) require(version >= CHANNEL_EFFECT_RANGE_VERSION)
            if (recordVersion == DISPLACEMENT_EFFECT_RECORD_VERSION) require(version >= DISPLACEMENT_VERSION)
            var hasBevelInStack = false
            var hasDisplacementInStack = false
            var hasBrightnessInStack = false
            var hasChannelInStack = false
            val id = readHierarchyId(layer.get(LAYER_ID))
            val scope = requireNotNull(ProLayerKind.valueOf(layer.get("kind") as String).effectScope())
            require(stack.get("owner") == id && stack.get("scope") == scope.name)
            val instances = stack.getJSONArray("instances")
            require(instances.length() in 1..ProEffectStack.MAX_EFFECTS &&
                ids.size + instances.length() <= ProMath.MAX_EFFECT_INSTANCES)
            var layerSource = layer.optJSONObject(PAINTED_MASK)?.readPaintedSource()
            for (instance in 0 until instances.length()) {
                val record = instances.getJSONObject(instance)
                val effectId = readHierarchyId(record.get("id"))
                val hasMask = record.has(FILTER_MASK)
                val kind = record.get("kind") as String
                val isBevel = kind == INSET_BEVEL
                val isDisplacement = kind == DISPLACEMENT
                val isSpatial = isBevel || isDisplacement
                val hasRange = record.has(BRIGHTNESS_RANGE)
                require(record.length() == 5 + listOf(hasMask, isSpatial, hasRange).count { it })
                require(ids.add(effectId))
                if (hasRange) {
                    require((!isSpatial || (isBevel && version >= PHOTO_BEVEL_RANGE_VERSION) ||
                        (isDisplacement && version >= DISPLACEMENT_RANGE_VERSION)) &&
                        recordVersion >= CONDITIONAL_EFFECT_RECORD_VERSION && scope != ProEffectScope.GROUP_OUTPUT)
                    hasPhotoBevelRange = hasPhotoBevelRange || isBevel
                    hasDisplacementRange = hasDisplacementRange || isDisplacement
                    val range = record.getJSONObject(BRIGHTNESS_RANGE)
                        .readBrightnessRange(recordVersion >= CHANNEL_EFFECT_RANGE_RECORD_VERSION)
                    hasChannelInStack = hasChannelInStack || range.channel != ProEffectRangeChannel.BRIGHTNESS
                    hasBrightnessInStack = true
                }
                if (isSpatial) {
                    require(recordVersion >= BEVEL_EFFECT_RECORD_VERSION && scope == ProEffectScope.LAYER_CONTENT)
                    if (isDisplacement) {
                        require(recordVersion == DISPLACEMENT_EFFECT_RECORD_VERSION && !hasDisplacementInStack)
                        hasDisplacementInStack = true
                    } else hasBevelInStack = true
                    val style = record.getJSONObject(if (isDisplacement) DISPLACEMENT_SOURCE else BEVEL_SOURCE)
                    val keys = setOf("placement", "source")
                    if (isDisplacement && style.has(DISPLACEMENT_AXIS)) {
                        require(version >= VERTICAL_DISPLACEMENT_VERSION &&
                            style.get(DISPLACEMENT_AXIS) == ProDisplacementAxis.VERTICAL.name)
                        require(style.keys().asSequence().toSet() == keys + DISPLACEMENT_AXIS)
                        hasVerticalDisplacement = true
                    } else require(style.keys().asSequence().toSet() == keys)
                    require(style.get("placement") == layer.getJSONObject("sourcePlacement").get("id"))
                    val encoded = style.getJSONObject("source")
                    require(encoded.keys().asSequence().toSet() == setOf("width", "height", "sha256", "bytes"))
                    val source = style.readPaintedSource()
                    require(ProInsetBevel.supportsSize(source.size) &&
                        source.size == layer.getJSONObject("sourceSize").readPaintedSourceSize())
                    require(layerSource == null || layerSource == source)
                    layerSource = source
                } else require(ProPixelEffect.valueOf(kind) != ProPixelEffect.NONE)
                effectAmount(record)
                exactInteger(record.get("strength"), 0L..255L)
                require(record.get("enabled") is Boolean)
                if (hasMask) {
                    require(version >= FILTER_MASK_VERSION && scope == ProEffectScope.LAYER_CONTENT)
                    val mask = record.getJSONObject(FILTER_MASK)
                    val keys = setOf("id", "effect", "layer", "placement", "source", "strokes")
                    val hasRefinedRange = mask.has(ProColorRangeCodec.FIELD)
                    val hasFixedAttachment = mask.has(FIXED_FILTER_RANGE_ATTACHMENT)
                    var expectedKeys = keys
                    if (mask.has("enabled")) {
                        require(version >= DISABLED_FILTER_MASK_VERSION && mask.get("enabled") == false)
                        expectedKeys = expectedKeys + "enabled"
                    }
                    if (hasRefinedRange) {
                        require(version >= FILTER_REFINED_RANGE_VERSION)
                        if (isSpatial) {
                            require(!hasFixedAttachment &&
                                ((isBevel && version >= BEVEL_REFINED_MASK_RANGE_VERSION) ||
                                    (isDisplacement && version >= DISPLACEMENT_RANGE_VERSION)))
                            hasBevelMaskRange = hasBevelMaskRange || isBevel
                            hasDisplacementRange = hasDisplacementRange || isDisplacement
                        }
                        expectedKeys = expectedKeys + ProColorRangeCodec.FIELD + COLOR_RANGE_REFINEMENT
                    }
                    if (hasFixedAttachment) {
                        require(version >= FIXED_FILTER_RANGE_VERSION && hasRefinedRange)
                        val attachment = ProPaintedMaskAttachmentCodec.decode(
                            mask.getJSONObject(FIXED_FILTER_RANGE_ATTACHMENT)
                        )
                        require(attachment.isFilterBaseAttachment() &&
                            (version >= ROTATED_FIXED_FILTER_RANGE_VERSION || attachment.mask.rotationDegrees == 0f))
                        if (attachment.linked) {
                            require(version >= LINKED_FILTER_RANGE_VERSION && !mask.has(FIXED_FILTER_RANGE_MIRRORED))
                            hasLinkedRange = true
                        }
                        expectedKeys = expectedKeys + FIXED_FILTER_RANGE_ATTACHMENT
                        if (mask.has(FIXED_FILTER_RANGE_MIRRORED)) {
                            require(version >= MIRRORED_FIXED_FILTER_RANGE_VERSION && mask.get(FIXED_FILTER_RANGE_MIRRORED) == true)
                            expectedKeys = expectedKeys + FIXED_FILTER_RANGE_MIRRORED
                        }
                        hasFixedRange = true
                    }
                    require(mask.keys().asSequence().toSet() == expectedKeys)
                    require(masks.add(readHierarchyId(mask.get("id"))))
                    require(mask.get("effect") == effectId && mask.get("layer") == id)
                    require(mask.get("placement") == layer.getJSONObject("sourcePlacement").get("id"))
                    val encoded = mask.getJSONObject("source")
                    require(encoded.keys().asSequence().toSet() == setOf("width", "height", "sha256", "bytes"))
                    val source = mask.readPaintedSource()
                    require(source.size == layer.getJSONObject("sourceSize").readPaintedSourceSize())
                    require(layerSource == null || layerSource == source)
                    layerSource = source
                }
            }
            val expectedVersion = when {
                hasDisplacementInStack -> DISPLACEMENT_EFFECT_RECORD_VERSION
                hasChannelInStack -> CHANNEL_EFFECT_RANGE_RECORD_VERSION
                hasBrightnessInStack -> CONDITIONAL_EFFECT_RECORD_VERSION
                hasBevelInStack -> BEVEL_EFFECT_RECORD_VERSION
                else -> EFFECT_RECORD_VERSION
            }
            require(recordVersion == expectedVersion)
            hasBevel = hasBevel || hasBevelInStack
            hasBrightness = hasBrightness || hasBrightnessInStack
            hasChannelRange = hasChannelRange || hasChannelInStack
            hasDisplacement = hasDisplacement || hasDisplacementInStack
        }
        require(ids.intersect(masks).isEmpty())
        if (version == EFFECT_STACK_VERSION) require(ids.isNotEmpty())
        if (version == FILTER_MASK_VERSION) require(masks.isNotEmpty())
        if (version == INSET_BEVEL_VERSION) require(hasBevel)
        if (version == CONDITIONAL_EFFECT_VERSION) require(hasBrightness)
        if (version == CHANNEL_EFFECT_RANGE_VERSION) require(hasChannelRange)
        if (version == DISPLACEMENT_VERSION) require(hasDisplacement)
        if (version == VERTICAL_DISPLACEMENT_VERSION) require(hasVerticalDisplacement)
        if (version == FIXED_FILTER_RANGE_VERSION) require(hasFixedRange)
        if (version == LINKED_FILTER_RANGE_VERSION) require(hasLinkedRange)
        if (version == BEVEL_REFINED_MASK_RANGE_VERSION) require(hasBevelMaskRange)
        if (version == PHOTO_BEVEL_RANGE_VERSION) require(hasPhotoBevelRange)
        if (version == DISPLACEMENT_RANGE_VERSION) require(hasDisplacementRange)
        return ids
    }

    /** Decodes the stable records after the whole document's effect preflight. */
    private fun validateCubicBudget(layers: JSONArray, version: Int) {
        val ids = mutableSetOf<String>()
        var contours = 0
        var nodes = 0
        var hasDifference = false
        var hasUnion = false
        var hasOverlap = false
        var hasBooleanGradient = false
        var hasBooleanDash = false
        var hasMultiContourBoolean = false
        for (index in 0 until layers.length()) {
            val layer = layers.getJSONObject(index)
            if (!layer.has(ProCubicPathCodec.FIELD)) continue
            require(version >= CUBIC_PATH_VERSION && layer.get("kind") == ProLayerKind.SHAPE.name)
            val owner = readHierarchyId(layer.get(LAYER_ID))
            val budget = ProCubicPathCodec.validateBudget(layer.getJSONObject(ProCubicPathCodec.FIELD), owner,
                allowGradientFill = version >= CUBIC_GRADIENT_VERSION,
                allowDifference = version >= CUBIC_DIFFERENCE_VERSION,
                allowUnion = version >= CUBIC_UNION_VERSION,
                allowOverlap = version >= CUBIC_OVERLAP_VERSION,
                allowBooleanGradient = version >= CUBIC_BOOLEAN_GRADIENT_VERSION,
                allowBooleanDash = version >= CUBIC_BOOLEAN_DASH_VERSION,
                allowMultiContourBoolean = version >= CUBIC_MULTI_CONTOUR_BOOLEAN_VERSION)
            hasDifference = hasDifference || budget.hasDifference
            hasUnion = hasUnion || budget.hasUnion
            hasOverlap = hasOverlap || budget.hasOverlap
            hasBooleanGradient = hasBooleanGradient || budget.hasBooleanGradient
            hasBooleanDash = hasBooleanDash || budget.hasBooleanDash
            hasMultiContourBoolean = hasMultiContourBoolean || budget.hasMultiContourBoolean
            require(ids.add(budget.pathId))
            contours += budget.contourCount
            nodes += budget.nodeCount
            require(contours <= ProMath.MAX_DOCUMENT_CUBIC_CONTOURS && nodes <= ProMath.MAX_DOCUMENT_CUBIC_NODES)
        }
        if (version == CUBIC_PATH_VERSION) require(ids.isNotEmpty())
        if (version == CUBIC_DIFFERENCE_VERSION) require(hasDifference)
        if (version == CUBIC_UNION_VERSION) require(hasUnion)
        if (version == CUBIC_OVERLAP_VERSION) require(hasOverlap)
        if (version == CUBIC_BOOLEAN_GRADIENT_VERSION) require(hasBooleanGradient)
        if (version == CUBIC_BOOLEAN_DASH_VERSION) require(hasBooleanDash)
        if (version == CUBIC_MULTI_CONTOUR_BOOLEAN_VERSION) require(hasMultiContourBoolean)
    }

    private fun prepareAuthoredRepairs(
        layers: JSONArray, version: Int
    ): Map<Pair<Int, String>, ProAuthoredCloneCodec.Prepared> {
        val ids = mutableSetOf<String>()
        val records = mutableMapOf<Pair<Int, String>, ProAuthoredCloneCodec.Prepared>()
        var donorPixels = 0
        val repairFields = listOf(ProAuthoredCloneCodec.FIELD to AUTHORED_CLONE_VERSION,
            AUTHORED_HEAL to AUTHORED_HEAL_VERSION)
        for (index in 0 until layers.length()) {
            val layer = layers.getJSONObject(index)
            for ((field, firstVersion) in repairFields) {
                if (!layer.has(field)) continue
                require(version >= firstVersion && layer.get("kind") == ProLayerKind.IMAGE.name)
                val record = ProAuthoredCloneCodec.prepare(layer.getJSONObject(field),
                    allowHarmonicFill = field == ProAuthoredCloneCodec.FIELD && version >= HARMONIC_FILL_VERSION,
                    allowSeamlessBlend = field == ProAuthoredCloneCodec.FIELD && version >= SEAMLESS_BLEND_VERSION,
                    allowAlignedClone = field == ProAuthoredCloneCodec.FIELD && version >= ALIGNED_CLONE_VERSION,
                    allowStackSampling = if (field == AUTHORED_HEAL) version >= HEAL_STACK_SAMPLING_VERSION
                        else version >= CLONE_STACK_SAMPLING_VERSION)
                require(record.target.layerId == layer.get(LAYER_ID) &&
                    record.target.placementId == layer.getJSONObject("sourcePlacement").get("id") &&
                    record.target.size == layer.getJSONObject("sourceSize").readPaintedSourceSize())
                require(record.operationIds.all(ids::add))
                donorPixels += record.donorPixels
                require(donorPixels <= ProAuthoredClone.MAX_DOCUMENT_PATCH_PIXELS)
                records[index to field] = record
            }
        }
        for ((field, firstVersion) in repairFields) {
            if (version == firstVersion) require(records.keys.any { it.second == field })
        }
        if (version == HARMONIC_FILL_VERSION) require(records.values.any { it.hasHarmonicFill })
        if (version == SEAMLESS_BLEND_VERSION) require(records.values.any { it.hasSeamlessBlend })
        if (version == ALIGNED_CLONE_VERSION) require(records.values.any { it.hasAlignedClone })
        if (version == CLONE_STACK_SAMPLING_VERSION) require(records.values.any { it.hasStackSampling })
        if (version == HEAL_STACK_SAMPLING_VERSION) require(records.any { (key, record) ->
            key.second == AUTHORED_HEAL && record.hasStackSampling
        })
        return records
    }

    private fun readLiquifyRecords(layers: JSONArray, version: Int): Map<Int, ProLiquifyRecord> {
        val records = mutableMapOf<Int, ProLiquifyRecord>()
        val ids = mutableSetOf<String>()
        var remaining = ProLiquifyRecord.MAX_DOCUMENT_POINTS
        var remainingMaterial = ProMaterialRetexture.MAX_DOCUMENT_POINTS
        for (index in 0 until layers.length()) {
            val layer = layers.getJSONObject(index)
            if (!layer.has(ProLiquifyCodec.FIELD)) continue
            require(version >= LIQUIFY_VERSION && layer.get("kind") == ProLayerKind.IMAGE.name)
            val record = ProLiquifyCodec.decode(layer.getJSONObject(ProLiquifyCodec.FIELD), remaining,
                allowMaterial = version >= MATERIAL_RETEXTURE_VERSION, remainingMaterialPoints = remainingMaterial,
                allowPull = version >= LIQUIFY_PULL_VERSION,
                allowRegion = version >= LIQUIFY_REGION_VERSION,
                allowMaterialRegion = version >= MATERIAL_REGION_VERSION,
                allowWarpedMaterialPhase = version >= LIQUIFY_MATERIAL_PHASE_VERSION)
            remainingMaterial -= record.material?.pointCount ?: 0
            require(!record.usesShapeModes || version >= LIQUIFY_MODES_VERSION)
            require(record.layerId == layer.get(LAYER_ID) &&
                record.placementId == layer.getJSONObject("sourcePlacement").get("id") &&
                record.source.size == layer.getJSONObject("sourceSize").readPaintedSourceSize())
            require(record.strokes.all { ids.add(it.id) })
            remaining -= record.strokes.sumOf { it.points.size }
            records[index] = record
        }
        if (version == LIQUIFY_VERSION) require(records.isNotEmpty())
        if (version == LIQUIFY_MODES_VERSION) require(records.values.any { it.usesShapeModes })
        if (version == MATERIAL_RETEXTURE_VERSION) require(records.values.any { it.material != null })
        if (version == LIQUIFY_PULL_VERSION) require(records.values.any { it.usesPull })
        if (version == LIQUIFY_REGION_VERSION) require(records.values.any { it.usesRegions })
        if (version == MATERIAL_REGION_VERSION) require(records.values.any { it.material?.baseRegion != null })
        if (version == LIQUIFY_MATERIAL_PHASE_VERSION) require(records.values.any { it.material?.followsWarp == true })
        return records
    }

    private fun readLocalToneRecords(layers: JSONArray, version: Int): Map<Int, ProLocalToneRecord> {
        val records = mutableMapOf<Int, ProLocalToneRecord>()
        val ids = mutableSetOf<String>()
        var remaining = ProLocalToneRecord.MAX_DOCUMENT_POINTS
        for (index in 0 until layers.length()) {
            val layer = layers.getJSONObject(index)
            if (!layer.has(ProLocalToneCodec.FIELD)) continue
            require(version >= LOCAL_TONE_VERSION && layer.get("kind") == ProLayerKind.IMAGE.name)
            val record = ProLocalToneCodec.decode(layer.getJSONObject(ProLocalToneCodec.FIELD), remaining,
                allowSharpen = version >= LOCAL_SHARPEN_VERSION, allowBlur = version >= LOCAL_BLUR_VERSION,
                allowGrain = version >= LOCAL_GRAIN_VERSION)
            require(record.layerId == layer.get(LAYER_ID) &&
                record.placementId == layer.getJSONObject("sourcePlacement").get("id") &&
                record.source.size == layer.getJSONObject("sourceSize").readPaintedSourceSize())
            require(record.strokes.all { ids.add(it.id) })
            remaining -= record.pointCount
            records[index] = record
        }
        if (version == LOCAL_TONE_VERSION) require(records.isNotEmpty())
        if (version == LOCAL_SHARPEN_VERSION) require(records.values.any { it.hasSharpen })
        if (version == LOCAL_BLUR_VERSION) require(records.values.any { it.hasBlur })
        if (version == LOCAL_GRAIN_VERSION) require(records.values.any { it.hasGrain })
        return records
    }

    private fun JSONObject.readEffectStack(version: Int): ProEffectStack {
        val owner = ProEffectOwner(ProEffectScope.valueOf(get("scope") as String), get("owner") as String)
        val instances = getJSONArray("instances")
        val allowChannel = getInt("version") >= CHANNEL_EFFECT_RANGE_RECORD_VERSION
        return ProEffectStack(owner, List(instances.length()) { index ->
            val item = instances.getJSONObject(index)
            val mask = item.optJSONObject(FILTER_MASK)?.let {
                val source = it.readPaintedSource()
                val refinedRange = it.optJSONObject(ProColorRangeCodec.FIELD)?.let { sampled ->
                    require(version >= FILTER_REFINED_RANGE_VERSION)
                    ProEffectMaskRange(
                        ProColorRangeCodec.decodeAfterPreflight(sampled, source.size),
                        it.getJSONObject(COLOR_RANGE_REFINEMENT).readColorRangeRefinement(),
                        it.optJSONObject(FIXED_FILTER_RANGE_ATTACHMENT)?.let(ProPaintedMaskAttachmentCodec::decode),
                        fixedBaseMirrored = it.has(FIXED_FILTER_RANGE_MIRRORED)
                    )
                }
                ProPaintedEffectMask(it.getString("id"), it.getString("effect"), it.getString("layer"),
                    it.getString("placement"), source,
                    ProMaskStrokeCodec.decode(it.getJSONArray("strokes"), strictFields = true,
                        allowOpacity = version >= FILTER_STROKE_OPACITY_VERSION,
                        allowPressure = version >= FILTER_STROKE_PRESSURE_VERSION,
                        allowFlow = version >= GROUP_FILTER_STROKE_FLOW_VERSION),
                    refinedRange, enabled = !it.has("enabled"))
            }
            val kind = item.get("kind") as String
            val bevel = if (kind == INSET_BEVEL) item.getJSONObject(BEVEL_SOURCE).let {
                ProInsetBevel(it.get("placement") as String, it.readPaintedSource())
            } else null
            val displacement = if (kind == DISPLACEMENT) item.getJSONObject(DISPLACEMENT_SOURCE).let {
                val axis = if (it.has(DISPLACEMENT_AXIS)) ProDisplacementAxis.VERTICAL else ProDisplacementAxis.HORIZONTAL
                ProDisplacement(it.get("placement") as String, it.readPaintedSource(), axis)
            } else null
            ProEffectInstance(item.get("id") as String,
                if (bevel != null || displacement != null) ProPixelEffect.NONE else ProPixelEffect.valueOf(kind),
                effectAmount(item), exactInteger(item.get("strength"), 0L..255L).toInt(), item.get("enabled") as Boolean,
                maskId = mask?.id, paintedMask = mask, insetBevel = bevel,
                brightnessRange = item.optJSONObject(BRIGHTNESS_RANGE)?.readBrightnessRange(allowChannel),
                displacement = displacement)
        })
    }

    private fun JSONObject.readPaintedSource(): ProMaskSourceRef {
        val encoded = getJSONObject("source")
        return ProMaskSourceRef(encoded.get("sha256") as String,
            exactInteger(encoded.get("bytes"), 1L..ProMaskSource.MAX_BYTES), encoded.readPaintedSourceSize())
    }

    private fun JSONObject.readOriginalIdentity(version: Int): ProMaskSourceRef? {
        if (!has(ORIGINAL_IDENTITY)) return null
        require(version >= ORIGINAL_IDENTITY_VERSION && get("kind") == ProLayerKind.IMAGE.name)
        readHierarchyId(get(LAYER_ID))
        require(getJSONObject("sourcePlacement").get("id") is String)
        val encoded = getJSONObject(ORIGINAL_IDENTITY)
        require(encoded.length() == 4)
        val source = ProMaskSourceRef(encoded.get("sha256") as String,
            exactInteger(encoded.get("bytes"), 1L..ProMaskSource.MAX_BYTES), encoded.readPaintedSourceSize())
        require(source.size == getJSONObject("sourceSize").readPaintedSourceSize())
        return source
    }

    private fun JSONObject.readColorRangeRefinement(): ProColorRangeRefinement {
        require(keys().asSequence().toSet() == setOf("operation", "radiusPx"))
        val radius = get("radiusPx")
        require(radius is Int || radius is Long)
        return ProColorRangeRefinement(ProColorRangeRefinementOperation.valueOf(get("operation") as String),
            exactInteger(radius, 1L..ProColorRangeRefinement.MAX_RADIUS.toLong()).toInt())
    }

    private fun JSONObject.readPhotoMaskDensity(): Int {
        if (!has("density")) return 255
        val value = get("density")
        require(value is Int || value is Long)
        return exactInteger(value, 0L..254L).toInt()
    }

    private fun JSONObject.readPaintedMaskAttachment(version: Int): ProPaintedMaskAttachment? =
        if (has(ProPaintedMaskAttachmentCodec.FIELD)) {
            ProPaintedMaskAttachmentCodec.decode(getJSONObject(ProPaintedMaskAttachmentCodec.FIELD),
                allowFixedPerspective = version >= FROZEN_PAINTED_PERSPECTIVE_VERSION)
        } else null

    private fun JSONObject.readPaintedMask(version: Int): ProPaintedMask {
        val source = readPaintedSource()
        val layer = get("layer") as String
        val placement = get("placement") as String
        val coverage = ProMaskStrokeCodec.decode(getJSONArray("strokes"),
            strictFields = has(LINKED_SELECTION), allowOpacity = version >= PAINTED_STROKE_OPACITY_VERSION,
            allowPressure = version >= PAINTED_STROKE_PRESSURE_VERSION, allowFlow = version >= PAINTED_STROKE_FLOW_VERSION)
        val subject = if (has(ProSubjectMatteCodec.FIELD)) {
            ProSubjectMatteCodec.decodeAfterPreflight(getJSONObject(ProSubjectMatteCodec.FIELD),
                ProSubjectBasis(layer, placement, source))
        } else null
        val colorRange = if (has(ProColorRangeCodec.FIELD)) {
            ProColorRangeCodec.decodeAfterPreflight(getJSONObject(ProColorRangeCodec.FIELD), source.size)
        } else null
        val imported = if (has(ProImportedPixelMaskCodec.FIELD)) {
            ProImportedPixelMaskCodec.decodeAfterPreflight(getJSONObject(ProImportedPixelMaskCodec.FIELD), source.size)
        } else null
        val attachment = readPaintedMaskAttachment(version)
        val colorRangeRefinement = if (has(COLOR_RANGE_REFINEMENT)) {
            getJSONObject(COLOR_RANGE_REFINEMENT).readColorRangeRefinement()
        } else null
        val linked = if (has(LINKED_SELECTION)) {
            require(version >= PAINTED_LINKED_SELECTION_VERSION)
            getJSONObject(LINKED_SELECTION).readCompoundMask(version)
        } else null
        return ProPaintedMask(get("id") as String, layer, placement, source, coverage, get("enabled") as Boolean,
            subject, colorRange, imported, attachment, colorRangeRefinement, linked, readPhotoMaskDensity())
    }

    private fun JSONObject.readCompoundMask(version: Int): ProCompoundMask =
        ProCompoundMaskCodec.decode(this,
            allowRefinement = version >= AUTHORED_REFINEMENT_VERSION,
            allowInversion = version >= SELECTION_INVERSION_VERSION,
            allowRefinedInversion = version >= REFINED_SELECTION_INVERSION_VERSION,
            allowGroup = version >= GROUPED_SAVED_SELECTION_VERSION,
            allowCoverage = version >= SAVED_SELECTION_COVERAGE_VERSION,
            allowExtendedCoverage = version >= EXTENDED_SELECTION_COVERAGE_VERSION,
            allowCoverageFeather = version >= FEATHER_SELECTION_COVERAGE_VERSION,
            allowCoverageGrowShrink = version >= GROW_SHRINK_SELECTION_COVERAGE_VERSION)

    private fun List<ProLayerNode>.toHierarchyJson(): JSONArray = JSONArray().also { encoded ->
        for (node in this) {
            encoded.put(JSONObject().apply {
                put("kind", if (node is ProLayerNode.Group) "group" else "layer")
                put("id", node.id)
                put("locked", node.locked)
                when (node) {
                    is ProLayerNode.Layer -> node.clippingBase?.let { put("clippingBase", it) }
                    is ProLayerNode.Group -> {
                        put("name", node.name)
                        put("opacity", node.opacity.toDouble())
                        put("children", node.children.toHierarchyJson())
                        node.mask?.let { put("mask", ProGroupMaskCodec.encode(it)) }
                        if (node.compositing == ProGroupCompositing.PASS_THROUGH) {
                            put(GROUP_COMPOSITING, node.compositing.name)
                        }
                        if (!node.visible) put(GROUP_VISIBILITY, false)
                        node.effectStack?.let { stack ->
                            val legacy = stack.legacyGroupInvert()
                            if (legacy != null) {
                                put(GROUP_EFFECT, JSONObject()
                                    .put("owner", stack.owner.id)
                                    .put("id", legacy.id)
                                    .put("enabled", legacy.enabled))
                            } else {
                                val instances = JSONArray()
                                stack.effects.forEach { effect ->
                                    instances.put(effect.toNativeEffectHeader().apply {
                                        effect.brightnessRange?.let { put(BRIGHTNESS_RANGE, it.toNativeJson()) }
                                        effect.groupMask?.let {
                                            put(GROUP_FILTER_MASK, ProGroupMaskCodec.encode(it, expectedEffectId = effect.id))
                                        }
                                        if (effect.groupBevelLight != ProGroupBevelLight.UPPER_LEFT) {
                                            put(GROUP_BEVEL_LIGHT, effect.groupBevelLight.name)
                                        }
                                        effect.groupOuterStroke?.let { put(GROUP_STROKE_COLOR, it.name) }
                                        if (effect.groupShadowSoftness > 0) {
                                            put(GROUP_SHADOW_SOFTNESS, effect.groupShadowSoftness)
                                        }
                                        if (effect.groupShadowColor != ProGroupStrokeColor.BLACK) {
                                            put(GROUP_SHADOW_COLOR, effect.groupShadowColor.name)
                                        }
                                    })
                                }
                                put(GROUP_POINT_EFFECT_STACK, JSONObject()
                                    .put("owner", stack.owner.id).put("instances", instances))
                            }
                        }
                    }
                }
            })
        }
    }

    private fun readHierarchyId(value: Any): String {
        val id = value as String
        require(id.length == 36)
        val parsed = UUID.fromString(id)
        require(parsed.toString() == id && (parsed.mostSignificantBits != 0L || parsed.leastSignificantBits != 0L))
        return id
    }

    private fun JSONObject.requireGroupFilterMaskFields(version: Int) {
        val placed = has("placement")
        val selected = has("operations")
        val refined = has(ProAuthoredRefinementCodec.FIELD)
        val effectOwned = has("effect")
        require(!effectOwned || version >= GROUP_FILTER_OPACITY_VERSION)
        require(version >= GROUP_FILTER_MASK_VERSION &&
            length() == 8 + (if (placed) 1 else 0) + (if (selected) 1 else 0) + (if (refined) 1 else 0) +
                (if (effectOwned) 1 else 0) &&
            !has("pixelBase") && (!refined || selected))
        require((!selected && !refined) || version >= GROUP_FILTER_SELECTION_VERSION)
        if (placed) {
            require(version >= GROUP_FILTER_PLACEMENT_VERSION &&
                !getJSONObject("placement").has("canvasExtent"))
        }
    }

    private fun JSONObject.readGroupFilterMask(groupId: String, effectId: String, version: Int): ProGroupMask {
        requireGroupFilterMaskFields(version)
        val allowPlacement = version >= GROUP_FILTER_PLACEMENT_VERSION
        val allowSelection = version >= GROUP_FILTER_SELECTION_VERSION
        return ProGroupMaskCodec.decode(this, expectedGroupId = groupId, allowPressure = true, allowFlow = true,
            allowRefinement = allowSelection, allowInversion = allowSelection,
            allowRefinedInversion = allowSelection, allowGroup = allowSelection,
            allowCoverage = allowSelection, allowExtendedCoverage = allowSelection,
            allowCoverageFeather = allowSelection, allowCoverageGrowShrink = allowSelection,
            allowPlacement = allowPlacement, allowScale = allowPlacement, allowRotation = allowPlacement,
            allowEffectOpacity = version >= GROUP_FILTER_OPACITY_VERSION, expectedEffectId = effectId)
            .also { require(when {
                allowSelection -> it.isEditableEffectMask()
                allowPlacement -> it.isPlacedEffectMask()
                else -> it.isFixedEffectMask()
            }) }
    }

    private fun JSONObject.readGroupPointEffects(
        groupId: String, effectIds: MutableSet<String>, version: Int
    ): ProEffectStack {
        require(length() == 2 && readHierarchyId(get("owner")) == groupId)
        val encoded = getJSONArray("instances")
        require(encoded.length() in 1..ProEffectStack.MAX_EFFECTS &&
            effectIds.size + encoded.length() <= ProMath.MAX_EFFECT_INSTANCES)
        val effects = List(encoded.length()) { index ->
            val item = encoded.getJSONObject(index)
            val hasRange = item.has(BRIGHTNESS_RANGE)
            val hasLight = item.has(GROUP_BEVEL_LIGHT)
            val hasStrokeColor = item.has(GROUP_STROKE_COLOR)
            val hasSoftness = item.has(GROUP_SHADOW_SOFTNESS)
            val hasShadowColor = item.has(GROUP_SHADOW_COLOR)
            val hasFilterMask = item.has(GROUP_FILTER_MASK)
            require(item.length() == 5 +
                listOf(hasRange, hasLight, hasStrokeColor, hasSoftness, hasShadowColor, hasFilterMask).count { it })
            require(!hasRange || version >= GROUP_POINT_RANGE_VERSION)
            val effectId = readHierarchyId(item.get("id"))
            require(effectIds.add(effectId))
            val nativeKind = item.get("kind") as String
            val bevel = nativeKind == GROUP_INSET_BEVEL
            val shadow = nativeKind == GROUP_SHADOW
            val stroke = nativeKind == GROUP_OUTER_STROKE
            require(!hasFilterMask || (version >= GROUP_FILTER_MASK_VERSION &&
                (!(shadow || stroke) || version >= GROUP_STYLE_MASK_VERSION) &&
                (!bevel || version >= GROUP_BEVEL_MASK_VERSION)))
            require(stroke == hasStrokeColor)
            require(!hasLight || (bevel && version >= GROUP_BEVEL_LIGHT_VERSION))
            require(!hasSoftness || (shadow && version >= GROUP_SHADOW_SOFTNESS_VERSION))
            require(!hasShadowColor || (shadow && version >= GROUP_SHADOW_COLOR_VERSION))
            val shadowColor = if (hasShadowColor) {
                ProGroupStrokeColor.valueOf(item.get(GROUP_SHADOW_COLOR) as String)
                    .also { require(it != ProGroupStrokeColor.BLACK) }
            } else ProGroupStrokeColor.BLACK
            val softness = if (hasSoftness) {
                exactInteger(item.get(GROUP_SHADOW_SOFTNESS), 1L..ProGroupShadow.softnesses.last.toLong()).toInt()
            } else 0
            val kind = when {
                bevel -> {
                    require(version >= GROUP_INSET_BEVEL_VERSION && (!hasRange || version >= GROUP_BEVEL_RANGE_VERSION))
                    ProPixelEffect.NONE
                }
                shadow -> {
                    require(version >= GROUP_SHADOW_VERSION && (!hasRange || version >= GROUP_SHADOW_RANGE_VERSION))
                    ProPixelEffect.NONE
                }
                stroke -> {
                    require(version >= GROUP_OUTER_STROKE_VERSION &&
                        (!hasRange || version >= GROUP_STROKE_RANGE_VERSION))
                    ProPixelEffect.NONE
                }
                else -> ProPixelEffect.valueOf(nativeKind).also { require(it.supportsIsolatedGroupOutput()) }
            }
            val range = if (hasRange) item.getJSONObject(BRIGHTNESS_RANGE)
                .readBrightnessRange(allowChannel = version >= GROUP_CHANNEL_RANGE_VERSION) else null
            val light = if (hasLight) {
                ProGroupBevelLight.valueOf(item.get(GROUP_BEVEL_LIGHT) as String)
                    .also { require(it != ProGroupBevelLight.UPPER_LEFT) }
            } else ProGroupBevelLight.UPPER_LEFT
            val filterMask = if (hasFilterMask) {
                item.getJSONObject(GROUP_FILTER_MASK).readGroupFilterMask(groupId, effectId, version)
            } else null
            ProEffectInstance(effectId, kind, effectAmount(item),
                exactInteger(item.get("strength"), 0L..255L).toInt(), item.get("enabled") as Boolean,
                maskId = filterMask?.id, groupMask = filterMask,
                brightnessRange = range, groupInsetBevel = bevel, groupBevelLight = light, groupShadow = shadow,
                groupOuterStroke = if (stroke) ProGroupStrokeColor.valueOf(item.get(GROUP_STROKE_COLOR) as String)
                    else null, groupShadowSoftness = softness, groupShadowColor = shadowColor)
        }
        return ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, groupId), effects)
            .also { require(it.legacyGroupInvert() == null) }
    }

    private fun readHierarchy(
        roots: JSONArray, layers: JSONArray, allowGroupMask: Boolean, allowRefinement: Boolean,
        allowPassThrough: Boolean, allowVisibility: Boolean, allowGroupPressure: Boolean,
        version: Int, effectIds: MutableSet<String>
    ): ProLayerTree {
        val expected = List(layers.length()) { index ->
            readHierarchyId(layers.getJSONObject(index).get(LAYER_ID))
        }
        require(expected.toSet().size == expected.size)
        val seen = mutableSetOf<String>()
        var leafIndex = 0
        var groups = 0

        fun readSiblings(encoded: JSONArray, depth: Int): List<ProLayerNode> {
            require(depth <= ProLayerTree.MAX_GROUP_DEPTH + 1 &&
                encoded.length() <= ProLayerTree.MAX_LAYERS + ProLayerTree.MAX_GROUPS)
            var clippingBase: String? = null
            return List(encoded.length()) { index ->
                val node = encoded.getJSONObject(index)
                val id = readHierarchyId(node.get("id"))
                require(seen.add(id))
                val locked = node.get("locked") as Boolean
                when (node.get("kind")) {
                    "layer" -> {
                        val base = if (node.has("clippingBase")) readHierarchyId(node.get("clippingBase")) else null
                        require(node.length() == if (base == null) 3 else 4)
                        require(expected.getOrNull(leafIndex) == id)
                        leafIndex++
                        if (base == null) clippingBase = id else require(base == clippingBase)
                        ProLayerNode.Layer(id, locked, base)
                    }
                    "group" -> {
                        val hasMask = node.has("mask")
                        val hasCompositing = node.has(GROUP_COMPOSITING)
                        val hidden = node.has(GROUP_VISIBILITY)
                        val hasGroupEffect = node.has(GROUP_EFFECT)
                        val hasGroupPointStack = node.has(GROUP_POINT_EFFECT_STACK)
                        val expectedFields = 6 + listOf(hasMask, hasCompositing, hidden,
                            hasGroupEffect, hasGroupPointStack).count { it }
                        require(depth <= ProLayerTree.MAX_GROUP_DEPTH && node.length() == expectedFields &&
                            (!hasMask || allowGroupMask) && (!hasCompositing || allowPassThrough) &&
                            (!hidden || allowVisibility && node.get(GROUP_VISIBILITY) == false) &&
                            (!hasGroupEffect || version >= GROUP_EFFECT_VERSION && !hasCompositing) &&
                            (!hasGroupPointStack || version >= GROUP_POINT_EFFECT_VERSION &&
                                !hasCompositing && !hasGroupEffect))
                        val compositing = if (hasCompositing) {
                            require(node.get(GROUP_COMPOSITING) == ProGroupCompositing.PASS_THROUGH.name)
                            ProGroupCompositing.PASS_THROUGH
                        } else ProGroupCompositing.ISOLATED
                        require(++groups <= ProLayerTree.MAX_GROUPS)
                        val name = node.get("name") as String
                        require(name.isNotBlank() && name.length <= 42)
                        val opacity = unitFraction(node.get("opacity"))
                        val children = readSiblings(node.getJSONArray("children"), depth + 1)
                        clippingBase = id.takeIf { compositing == ProGroupCompositing.ISOLATED }
                        val mask = if (hasMask) ProGroupMaskCodec.decode(
                            node.getJSONObject("mask"), id, allowRefinement, allowPressure = allowGroupPressure,
                            allowFlow = version >= GROUP_FILTER_STROKE_FLOW_VERSION,
                            allowPixelBase = version >= GROUP_PIXEL_BASE_VERSION,
                            allowInversion = version >= SELECTION_INVERSION_VERSION,
                            allowRefinedInversion = version >= REFINED_SELECTION_INVERSION_VERSION,
                            allowGroup = version >= GROUPED_SAVED_SELECTION_VERSION,
                            allowCoverage = version >= SAVED_SELECTION_COVERAGE_VERSION,
                            allowExtendedCoverage = version >= EXTENDED_SELECTION_COVERAGE_VERSION,
                            allowCoverageFeather = version >= FEATHER_SELECTION_COVERAGE_VERSION,
                            allowCoverageGrowShrink = version >= GROW_SHRINK_SELECTION_COVERAGE_VERSION,
                            allowPlacement = version >= GROUP_MASK_PLACEMENT_VERSION,
                            allowScale = version >= GROUP_MASK_SCALE_VERSION,
                            allowRotation = version >= GROUP_MASK_ROTATION_VERSION,
                            allowCanvasExtent = version >= GROUP_MASK_CANVAS_EXTENT_VERSION
                        ) else null
                        val effectStack = when {
                            hasGroupEffect -> {
                                val effect = node.getJSONObject(GROUP_EFFECT)
                                require(effect.length() == 3 && readHierarchyId(effect.get("owner")) == id)
                                val effectId = readHierarchyId(effect.get("id"))
                                require(effectIds.size < ProMath.MAX_EFFECT_INSTANCES && effectIds.add(effectId))
                                val instance = ProEffectInstance(effectId, ProPixelEffect.INVERT,
                                    enabled = effect.get("enabled") as Boolean)
                                ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, id), listOf(instance))
                            }
                            hasGroupPointStack -> node.getJSONObject(GROUP_POINT_EFFECT_STACK)
                                .readGroupPointEffects(id, effectIds, version)
                            else -> null
                        }
                        ProLayerNode.Group(id, name, children, locked, opacity, mask, compositing,
                            visible = !hidden, effectStack = effectStack)
                    }
                    else -> throw IllegalArgumentException("Unknown Pro hierarchy node")
                }
            }
        }

        val nodes = readSiblings(roots, 1)
        require(leafIndex == expected.size)
        return ProLayerTree(nodes)
    }

    fun encode(document: ProDocument): String = encode(document) {}

    internal fun encode(document: ProDocument, checkActive: () -> Unit): String {
        checkActive()
        require(ProMath.valid(document))
        val layers = JSONArray()
        var recipeChars = 0
        document.layers.forEach { layer ->
            checkActive()
            layers.put(JSONObject().apply {
                put("uri", layer.uri); put("name", layer.name)
                layer.originalIdentity?.let { original ->
                    put(ORIGINAL_IDENTITY, original.size.toJson()
                        .put("sha256", original.sha256).put("bytes", original.bytes))
                }
                layer.precisionPng16?.let {
                    if (it.isTiffSource) {
                        put(TIFF_LAYER, ProPrecisionBridge.encodeTiffIdentity(it))
                    } else if (it.hasManagedProfile) {
                        put(MANAGED_PNG_LAYER, ProPrecisionBridge.encodeManagedIdentity(it))
                    } else {
                        val field = when (it.profile) {
                            RegularWorkingProfile.SRGB -> VERIFIED_SRGB_PNG_LAYER
                            RegularWorkingProfile.DISPLAY_P3 -> VERIFIED_P3_PNG_LAYER
                        }
                        put(field, ProPrecisionBridge.encodeIdentity(it))
                    }
                }
                put("x", layer.x.toDouble()); put("y", layer.y.toDouble())
                put("scale", layer.scale.toDouble()); put("opacity", layer.opacity.toDouble())
                put("visible", layer.visible); put("blend", layer.blend.name)
                put("kind", layer.kind.name); put("aspect", layer.aspect.toDouble())
                layer.sourceSize?.let { put("sourceSize", it.toJson()) }
                layer.sourcePlacement?.let {
                    put("sourcePlacement", JSONObject().put("id", it.id).put("x", it.x.toDouble())
                        .put("y", it.y.toDouble()).put("scale", it.scale.toDouble()))
                }
                put("rotate", layer.rotationDegrees.toDouble())
                put("effect", layer.effect.name); put("effectAmount", layer.effectAmount.toDouble())
                layer.effectStack?.let { put(EFFECT_STACK, it.toNativeJson()) }
                layer.cubicPath?.let { put(ProCubicPathCodec.FIELD, ProCubicPathCodec.encode(it, checkActive)) }
                layer.backdropGradient?.let {
                    put(BACKDROP_GRADIENT, JSONObject().put("layer", requireNotNull(layer.layerId))
                        .put("startArgb", it.startArgb).put("endArgb", it.endArgb).put("angle", it.angleDegrees))
                }
                layer.authoredClone?.let { put(ProAuthoredCloneCodec.FIELD, ProAuthoredCloneCodec.encode(it)) }
                layer.authoredHeal?.let { put(AUTHORED_HEAL, ProAuthoredCloneCodec.encode(it)) }
                layer.liquify?.let { put(ProLiquifyCodec.FIELD, ProLiquifyCodec.encode(it)) }
                layer.localTone?.let { put(ProLocalToneCodec.FIELD, ProLocalToneCodec.encode(it)) }
                if (layer.brushDynamics.isNotEmpty()) {
                    put(ProBrushDynamicsCodec.FIELD, ProBrushDynamicsCodec.encode(layer.brushDynamics))
                }
                layer.advancedPrecision?.let { put(ProLayerPrecisionCodec.FIELD, ProLayerPrecisionCodec.encode(it)) }
                layer.mask?.let { mask ->
                    val obj = JSONObject().apply {
                        put("kind", mask.kind.name)
                        put("x", mask.centerX.toDouble()); put("y", mask.centerY.toDouble())
                        put("width", mask.width.toDouble()); put("height", mask.height.toDouble())
                        put("invert", mask.inverted)
                        put("feather", mask.feather.toDouble())
                        mask.anchor?.let { anchor ->
                            put("imageAnchor", JSONObject().apply {
                                put("x", anchor.x.toDouble())
                                put("y", anchor.y.toDouble())
                                put("scale", anchor.scale.toDouble())
                                put("rotation", anchor.rotation.toDouble())
                                put("canvasAspect", anchor.canvasAspect.toDouble())
                                put("imageAspect", anchor.imageAspect.toDouble())
                                anchor.precision?.let { put(ProLayerPrecisionCodec.FIELD, ProLayerPrecisionCodec.encode(it)) }
                            })
                        }
                        put("points", JSONArray().also { arr ->
                            mask.points.forEach { point ->
                                arr.put(JSONArray().put(point.x.toDouble()).put(point.y.toDouble()))
                            }
                        })
                    }
                    put("mask", obj)
                }
                layer.paintedMask?.let { put(PAINTED_MASK, it.toJson(checkActive)) }
                layer.compoundMask?.let { put(COMPOUND_MASK, ProCompoundMaskCodec.encode(it)) }
                put("retouches", JSONArray().apply {
                    layer.retouches.forEach { mark ->
                        put(JSONObject().apply {
                            put("kind", mark.kind.name)
                            put("sx", mark.sourceX.toDouble()); put("sy", mark.sourceY.toDouble())
                            put("tx", mark.targetX.toDouble()); put("ty", mark.targetY.toDouble())
                            put("radius", mark.radius.toDouble())
                            put("strength", mark.strength.toDouble())
                        })
                    }
                })
                val edits = try {
                    EditDocumentCodec.encodeBounded(
                        layer.edits, minOf(EditDocumentCodec.MAX_ENCODED_CHARS, MAX_BYTES - recipeChars)
                    )
                } catch (_: EditDocumentCodec.RecipeTooLarge) {
                    throw ProjectTooLarge()
                }
                recipeChars += edits.length
                put("edits", edits)
                layer.layerId?.let { put(LAYER_ID, it) }
            })
        }
        val legacyAspectRange = LEGACY_ASPECT_MIN..LEGACY_ASPECT_MAX
        val extendedAspect = document.sourceAspectRatio != null || document.layers.any { layer ->
            val anchor = layer.mask?.anchor
            layer.aspect !in legacyAspectRange ||
                (anchor != null && (anchor.canvasAspect !in legacyAspectRange ||
                    anchor.imageAspect !in legacyAspectRange))
        }
        val pixelGeometry = document.canvasSize != null || document.layers.any { it.sourceSize != null }
        val colorRangePixels = document.layers.sumOf(ProLayer::colorRangeMaskPixels)
        return JSONObject().apply {
            put("version", when {
                document.psdCopyright != null -> PSD_COPYRIGHT_VERSION
                document.layers.any { layer ->
                    layer.effectStack?.effects?.any {
                        it.displacement != null && (it.brightnessRange != null || it.paintedMask?.refinedRange != null)
                    } == true
                } -> DISPLACEMENT_RANGE_VERSION
                document.oraExternalText != null -> ORA_EXTERNAL_TEXT_VERSION
                document.layerTree?.groupEffectStacks?.any { it.hasGroupStyleMask } == true ->
                    GROUP_STYLE_MASK_VERSION
                document.layers.any { layer ->
                    layer.effectStack?.effects?.any { it.insetBevel != null && it.brightnessRange != null } == true
                } -> PHOTO_BEVEL_RANGE_VERSION
                document.layerTree?.groupEffectMasks?.any { it.effectId != null } == true -> GROUP_FILTER_OPACITY_VERSION
                ProLayerPrecision.hasGroupedFreehandPhotoPerspective(document) -> GROUP_FREEHAND_MASK_VERSION
                document.layerTree?.groupEffectStacks?.any { it.hasGroupBevelMask } == true -> GROUP_BEVEL_MASK_VERSION
                document.layerTree?.groupEffectMasks?.any { it.selection != null } == true ->
                    GROUP_FILTER_SELECTION_VERSION
                document.layerTree?.groupEffectMasks?.any { !it.placement.isDefault } == true ->
                    GROUP_FILTER_PLACEMENT_VERSION
                document.layerTree?.groupEffectMasks?.isNotEmpty() == true -> GROUP_FILTER_MASK_VERSION
                ProLayerPrecision.hasFrozenPaintedPerspectiveUnderGroupMask(document) -> MASKED_GROUP_FROZEN_MASK_VERSION
                ProLayerPrecision.hasFrozenPaintedPerspectiveInGroup(document) -> GROUP_FROZEN_MASK_VERSION
                document.layerTree?.groupEffectStacks?.any { it.hasGroupShadowRange } == true -> GROUP_SHADOW_RANGE_VERSION
                document.hasFrozenPaintedPerspective() -> FROZEN_PAINTED_PERSPECTIVE_VERSION
                document.layers.any { it.liquify?.material?.followsWarp == true } -> LIQUIFY_MATERIAL_PHASE_VERSION
                document.layerTree?.groupEffectStacks?.any { it.hasGroupStrokeRange } == true -> GROUP_STROKE_RANGE_VERSION
                document.layers.any { layer ->
                    layer.effectStack?.effects?.any { it.insetBevel != null && it.paintedMask?.refinedRange != null } == true
                } -> BEVEL_REFINED_MASK_RANGE_VERSION
                ProLayerPrecision.hasExtendedGroupPaintedPhotoPerspective(document) ->
                    EXTENDED_GROUP_PAINTED_PHOTO_PERSPECTIVE_VERSION
                ProLayerPrecision.hasPaintedPhotoPerspectiveInGroup(document) -> GROUP_PAINTED_PHOTO_PERSPECTIVE_VERSION
                document.layerTree?.groupEffectStacks?.any { it.hasGroupBevelRange } == true -> GROUP_BEVEL_RANGE_VERSION
                document.hasFixedPaintedPhotoPerspective() -> FIXED_PAINTED_PHOTO_PERSPECTIVE_VERSION
                document.hasPaintedPhotoPerspective() -> PAINTED_PHOTO_PERSPECTIVE_VERSION
                ProLayerPrecision.hasNestedMaskedOrFeatheredPhotoPerspective(document) ->
                    NESTED_GROUP_PHOTO_PERSPECTIVE_VERSION
                document.layerTree?.groupMasks?.any { it.placement.canvasExtent != null } == true ->
                    GROUP_MASK_CANVAS_EXTENT_VERSION
                ProLayerPrecision.hasGroupedEllipsePhotoPerspective(document) -> GROUP_ELLIPSE_PHOTO_PERSPECTIVE_VERSION
                document.layerTree?.groupEffectStacks?.any { it.hasColoredGroupShadow } == true -> GROUP_SHADOW_COLOR_VERSION
                document.layers.any { layer ->
                    layer.effectStack?.effects?.any { it.displacement?.axis == ProDisplacementAxis.VERTICAL } == true
                } -> VERTICAL_DISPLACEMENT_VERSION
                document.layers.any { it.hasMirroredLinkedEffectMaskBase } -> MIRRORED_LINKED_FILTER_RANGE_VERSION
                document.layers.any { it.precisionPng16?.isTiffSource == true } -> TIFF_LAYER_VERSION
                document.layers.any { it.precisionPng16?.hasManagedProfile == true } -> MANAGED_PNG_LAYER_VERSION
                ProLayerPrecision.hasFeatheredPhotoPerspectiveInGroup(document) -> GROUP_FEATHERED_PHOTO_PERSPECTIVE_VERSION
                document.hasPhotoPerspectiveUnderGroupMask(requirePhotoMask = true) ->
                    OWNED_AND_GROUP_MASK_PHOTO_PERSPECTIVE_VERSION
                document.layers.any { it.precisionPng16?.profile == RegularWorkingProfile.SRGB } ->
                    VERIFIED_SRGB_PNG_LAYER_VERSION
                document.layers.any { it.precisionPng16 != null } -> VERIFIED_P3_PNG_LAYER_VERSION
                document.hasPhotoPerspectiveUnderGroupMask() -> GROUP_MASK_PHOTO_PERSPECTIVE_VERSION
                document.hasClippedPhotoPerspective(requireMask = true) -> MASKED_CLIPPED_PHOTO_PERSPECTIVE_VERSION
                document.hasFeatheredPhotoPerspective() -> FEATHERED_PHOTO_PERSPECTIVE_VERSION
                document.hasClippedPhotoPerspective() -> CLIPPED_PHOTO_PERSPECTIVE_VERSION
                document.hasHardContourPhotoPerspective() -> HARD_CONTOUR_PHOTO_PERSPECTIVE_VERSION
                document.layerTree?.groupMasks?.any { it.placement.isRotated } == true -> GROUP_MASK_ROTATION_VERSION
                document.layerTree?.groupMasks?.any { it.placement.isScaled } == true -> GROUP_MASK_SCALE_VERSION
                document.layerTree?.groupMasks?.any { !it.placement.isDefault } == true -> GROUP_MASK_PLACEMENT_VERSION
                document.layers.any { it.hasLinkedEffectMaskBase } -> LINKED_FILTER_RANGE_VERSION
                document.layers.any { it.hasDisabledFilterMask } -> DISABLED_FILTER_MASK_VERSION
                document.layers.any { (it.paintedMask?.density ?: 255) != 255 } -> PHOTO_MASK_DENSITY_VERSION
                document.layers.any { it.hasMirroredFixedEffectMaskBase } -> MIRRORED_FIXED_FILTER_RANGE_VERSION
                document.layers.any { it.hasRotatedFixedEffectMaskBase } -> ROTATED_FIXED_FILTER_RANGE_VERSION
                document.layerTree?.groupEffectStacks?.any { it.hasSoftGroupShadow } == true -> GROUP_SHADOW_SOFTNESS_VERSION
                document.layers.any { it.hasFixedEffectMaskBase } -> FIXED_FILTER_RANGE_VERSION
                document.layers.any { it.cubicPath?.hasMultiContourBoolean == true } ->
                    CUBIC_MULTI_CONTOUR_BOOLEAN_VERSION
                document.layerTree?.groupEffectStacks?.any { it.hasGroupOuterStroke } == true ->
                    GROUP_OUTER_STROKE_VERSION
                document.hasMaskedPhotoPerspective() -> MASKED_PHOTO_PERSPECTIVE_VERSION
                document.hasPhotoPerspective() -> PHOTO_PERSPECTIVE_VERSION
                document.layers.any { it.cubicPath?.hasBooleanDash == true } -> CUBIC_BOOLEAN_DASH_VERSION
                document.layers.any { layer ->
                    layer.effectStack?.effects?.any { it.paintedMask?.refinedRange != null } == true
                } -> FILTER_REFINED_RANGE_VERSION
                document.layers.any { it.paintedMask?.linkedSelection != null } -> PAINTED_LINKED_SELECTION_VERSION
                document.hasGrowShrinkSelectionCoverage() -> GROW_SHRINK_SELECTION_COVERAGE_VERSION
                document.hasRefinedSelectionCoverage() -> FEATHER_SELECTION_COVERAGE_VERSION
                document.hasExtendedSelectionCoverage() -> EXTENDED_SELECTION_COVERAGE_VERSION
                document.hasSavedSelectionCoverage() -> SAVED_SELECTION_COVERAGE_VERSION
                document.hasGroupedSavedSelection() -> GROUPED_SAVED_SELECTION_VERSION
                document.layers.any { layer -> layer.paintedMask?.let { mask ->
                    mask.colorRangeRefinement != null &&
                        mask.source.size.pixelCount > ProColorRangeRefinement.LEGACY_MAX_SOURCE_PIXELS
                } == true } -> LARGE_COLOR_RANGE_REFINEMENT_VERSION
                usesLargeColorRange(colorRangePixels, document.savedColorRanges) -> LARGE_COLOR_RANGE_VERSION
                document.layers.any { it.cubicPath?.hasBooleanGradient == true } -> CUBIC_BOOLEAN_GRADIENT_VERSION
                document.layers.any { it.paintedMask?.subject?.usesExtendedCoverage == true } ->
                    NATIVE_SUBJECT_COVERAGE_VERSION
                document.hasRefinedSelectionInversion() -> REFINED_SELECTION_INVERSION_VERSION
                document.hasSelectionInversion() -> SELECTION_INVERSION_VERSION
                document.layers.any { it.authoredHeal?.hasStackSampling == true } -> HEAL_STACK_SAMPLING_VERSION
                document.layerTree?.groupMasks?.any { it.pixelBase != null } == true -> GROUP_PIXEL_BASE_VERSION
                document.layerTree?.groupEffectStacks?.any { it.hasGroupShadow } == true -> GROUP_SHADOW_VERSION
                document.layers.any { it.authoredClone?.hasStackSampling == true } -> CLONE_STACK_SAMPLING_VERSION
                document.layers.any { it.liquify?.material?.baseRegion != null } -> MATERIAL_REGION_VERSION
                document.layerTree?.groupEffectStacks?.any { it.hasGroupBevelLight } == true -> GROUP_BEVEL_LIGHT_VERSION
                document.layerTree?.groupMasks?.any { it.hasFlow } == true || document.layers.any { layer ->
                    layer.effectStack?.effects?.any { it.paintedMask?.hasFlow == true } == true
                } -> GROUP_FILTER_STROKE_FLOW_VERSION
                document.layers.any { layer ->
                    layer.paintedMask?.coverage?.strokes?.any { it.flowPercent != null } == true
                } -> PAINTED_STROKE_FLOW_VERSION
                document.layers.any {
                    val kind = it.cubicPath?.booleanOperation?.kind
                    kind == ProCubicBooleanKind.INTERSECT || kind == ProCubicBooleanKind.XOR
                } -> CUBIC_OVERLAP_VERSION
                document.layerTree?.groupEffectStacks?.any { it.hasGroupInsetBevel } == true -> GROUP_INSET_BEVEL_VERSION
                document.layers.any { it.cubicPath?.booleanOperation?.kind == ProCubicBooleanKind.UNION } -> CUBIC_UNION_VERSION
                document.layers.any { it.cubicPath?.booleanOperation?.kind == ProCubicBooleanKind.DIFFERENCE } -> CUBIC_DIFFERENCE_VERSION
                document.layerTree?.groupEffectStacks?.any { it.hasChannelRange } == true -> GROUP_CHANNEL_RANGE_VERSION
                document.layerTree?.groupEffectStacks?.any { it.hasPointRange } == true -> GROUP_POINT_RANGE_VERSION
                document.layerTree?.groupEffectStacks?.any { it.legacyGroupInvert() == null } == true ->
                    GROUP_POINT_EFFECT_VERSION
                document.layerTree?.groupEffectStacks?.isNotEmpty() == true -> GROUP_EFFECT_VERSION
                document.layers.any { it.displacementSource() != null } -> DISPLACEMENT_VERSION
                document.layers.any { layer ->
                    layer.effectStack?.effects?.any { it.paintedMask?.hasOpacity == true } == true
                } -> FILTER_STROKE_OPACITY_VERSION
                document.layers.any { layer ->
                    layer.effectStack?.effects?.any { it.paintedMask?.hasPressure == true } == true
                } -> FILTER_STROKE_PRESSURE_VERSION
                document.layers.any { it.localTone?.hasGrain == true } -> LOCAL_GRAIN_VERSION
                document.layerTree?.groupMasks?.any { it.hasPressure } == true -> GROUP_STROKE_PRESSURE_VERSION
                document.layers.any { layer -> layer.paintedMask?.coverage?.strokes?.any {
                    it.pressureSamples != null
                } == true } -> PAINTED_STROKE_PRESSURE_VERSION
                document.layers.any { it.paintedMask?.colorRangeRefinement != null } -> COLOR_RANGE_REFINEMENT_VERSION
                document.savedColorRanges.ranges.isNotEmpty() -> SAVED_COLOR_RANGES_VERSION
                document.layerTree?.hasHiddenGroups == true -> GROUP_VISIBILITY_VERSION
                document.layers.any { it.effectStack?.hasChannelRange == true } -> CHANNEL_EFFECT_RANGE_VERSION
                document.layers.any { it.authoredClone?.hasAlignedClone == true } -> ALIGNED_CLONE_VERSION
                document.layers.any { it.localTone?.hasBlur == true } -> LOCAL_BLUR_VERSION
                document.layers.any { it.liquify?.usesRegions == true } -> LIQUIFY_REGION_VERSION
                document.layers.any { it.originalIdentity != null } -> ORIGINAL_IDENTITY_VERSION
                document.layers.any { it.hasPaintedStrokeOpacity() } -> PAINTED_STROKE_OPACITY_VERSION
                document.layers.any { layer ->
                    layer.effectStack?.effects?.any { it.brightnessRange != null } == true
                } -> CONDITIONAL_EFFECT_VERSION
                document.layers.any { it.localTone?.hasSharpen == true } -> LOCAL_SHARPEN_VERSION
                document.hasVectorPerspective() -> VECTOR_PERSPECTIVE_VERSION
                document.layers.any { layer ->
                    layer.authoredClone?.recipe?.operations?.any { it.kind == ProCloneOperationKind.SEAMLESS_BLEND } == true
                } -> SEAMLESS_BLEND_VERSION
                document.layers.any { it.paintedMask?.subject?.refinement != null } -> SUBJECT_MATTE_REFINEMENT_VERSION
                document.layers.any { it.liquify?.usesPull == true } -> LIQUIFY_PULL_VERSION
                document.layers.any { it.hasCubicGradient() } -> CUBIC_GRADIENT_VERSION
                document.layers.any { it.hasBristlesTip() } -> BRUSH_BRISTLES_VERSION
                document.layers.any { it.paintedMask?.attachment != null } -> PAINTED_ATTACHMENT_VERSION
                document.layers.any { it.localTone != null } -> LOCAL_TONE_VERSION
                document.layers.any { it.paintedMask?.subject?.opacity != null } -> SUBJECT_OPACITY_VERSION
                document.layers.any { it.insetBevelSource() != null } -> INSET_BEVEL_VERSION
                document.layers.any { it.paintedMask?.colorRange?.usesSetOperations == true } -> COLOR_RANGE_SET_VERSION
                document.layers.any { it.liquify?.material != null } -> MATERIAL_RETEXTURE_VERSION
                document.layers.any { it.hasStylusTilt() } -> BRUSH_STYLUS_TILT_VERSION
                document.layers.any { it.paintedMask?.importedPixelMask != null } -> IMPORTED_PIXEL_MASK_VERSION
                document.layers.any { layer ->
                    layer.authoredClone?.recipe?.operations?.any { it.kind == ProCloneOperationKind.HARMONIC_FILL } == true
                } -> HARMONIC_FILL_VERSION
                document.layers.any { it.hasTexturedTip() } -> BRUSH_TEXTURE_VERSION
                document.layers.any { it.backdropGradient != null } -> BACKDROP_GRADIENT_VERSION
                document.layers.any { it.paintedMask?.subject?.defringe != null } -> SUBJECT_DEFRINGE_VERSION
                document.layers.any { it.liquify?.usesShapeModes == true } -> LIQUIFY_MODES_VERSION
                document.layers.any { it.brushDynamics.isNotEmpty() } -> BRUSH_DYNAMICS_VERSION
                document.layers.any { it.liquify != null } -> LIQUIFY_VERSION
                document.layers.any { it.authoredHeal != null } -> AUTHORED_HEAL_VERSION
                document.layerTree?.hasPassThroughGroups == true -> PASS_THROUGH_GROUP_VERSION
                document.layers.any { it.effectMaskSource() != null } -> FILTER_MASK_VERSION
                document.layers.any { it.paintedMask?.colorRange != null } -> COLOR_RANGE_VERSION
                document.hasAdvancedPrecision() -> ADVANCED_PRECISION_VERSION
                document.layers.any { it.authoredClone != null } -> AUTHORED_CLONE_VERSION
                document.layers.any { it.cubicPath != null } -> CUBIC_PATH_VERSION
                document.hasAuthoredRefinement() -> AUTHORED_REFINEMENT_VERSION
                ProMath.sizedBlankCanvas(document) -> SIZED_CANVAS_VERSION
                document.layers.any { it.effectStack != null } -> EFFECT_STACK_VERSION
                document.layers.any { it.paintedMask?.subject != null } -> SUBJECT_MASK_VERSION
                document.layerTree?.groupMasks?.isNotEmpty() == true -> GROUP_MASK_VERSION
                document.savedSelections.channels.isNotEmpty() -> SAVED_SELECTION_VERSION
                document.layers.any { it.compoundMask != null } -> COMPOUND_MASK_VERSION
                document.layerTree != null -> LAYER_TREE_VERSION
                document.layers.any { it.paintedMask != null } -> PAINTED_MASK_VERSION
                document.layers.any { it.layerId != null } -> LAYER_ID_VERSION
                pixelGeometry -> PIXEL_GEOMETRY_VERSION
                extendedAspect -> EXTENDED_ASPECT_VERSION
                else -> MASK_ANCHOR_VERSION
            })
            put("aspect", document.aspect.name)
            document.sourceAspectRatio?.let { put("sourceAspectRatio", it.toDouble()) }
            document.canvasSize?.let { put("canvasSize", it.toJson()) }
            document.sourceCanvasSetup?.let { put("sourceCanvasSetup", it.toJson()) }
            if (document.linkedFinishes.isNotEmpty()) {
                put("linkedFinishes", JSONArray().also { items ->
                    document.linkedFinishes.forEach { items.put(NativeWorkCodec.encodeFinish(it)) }
                })
            }
            document.oraExternalText?.let {
                put(ORA_EXTERNAL_TEXT, JSONObject().put("path", ProOraExternalText.PATH)
                    .put("bytes", Base64.getEncoder().encodeToString(it.copyBytes())))
            }
            document.psdCopyright?.let {
                put(PSD_COPYRIGHT, JSONObject().put("name", Base64.getEncoder().encodeToString(it.copyNameBytes()))
                    .put("copyrighted", it.copyrighted))
            }
            put("background", document.background.name)
            put("layers", layers)
            document.layerTree?.let { put(LAYER_TREE, it.roots.toHierarchyJson()) }
            if (document.savedSelections.channels.isNotEmpty()) {
                put(SAVED_SELECTIONS, ProSavedSelectionsCodec.encode(document.savedSelections))
            }
            if (document.savedColorRanges.ranges.isNotEmpty()) {
                put(ProSavedColorRangesCodec.FIELD, ProSavedColorRangesCodec.encode(document.savedColorRanges))
            }
        }.toString().also {
            checkActive()
            if (it.toByteArray(Charsets.UTF_8).size > MAX_BYTES) throw ProjectTooLarge()
        }
    }
    private inline fun <reified T: Enum<T>> value(name: String, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: fallback

    private fun usesLargeColorRange(maskPixels: Long, saved: ProSavedColorRanges): Boolean =
        maskPixels > ProColorRangeMask.LEGACY_MAX_DOCUMENT_PIXELS ||
            saved.ranges.any { !ProColorRangeMask.supports(it.source.size, allowLargeSource = false) }

    fun decode(data: String): ProDocument? = decode(data, recoverLegacyRecipe = false)

    private fun decode(data: String, recoverLegacyRecipe: Boolean): ProDocument? {
        if (data.length > MAX_BYTES) return null
        return try {
            JsonReader(StringReader(data)).use { reader ->
                reader.isLenient = true
                val document = readProjectObject(reader, allowLegacyTrailing = true) ?: return null
                if (document.usesStrictEnvelopeWire() && data.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return null
                decode(document, recoverLegacyRecipe)
            }
        } catch (_: Exception) { null }
    }

    private fun ProDocument.hasVectorPerspective(): Boolean =
        layers.any { it.kind == ProLayerKind.SHAPE && it.advancedPrecision?.hasPerspective == true }

    private fun ProDocument.hasPhotoPerspective(): Boolean = layers.any { it.hasPhotoPerspective }

    private fun ProDocument.hasMaskedPhotoPerspective(): Boolean =
        layers.any { it.hasPhotoPerspective && it.mask != null }

    private fun ProDocument.hasClippedPhotoPerspective(requireMask: Boolean = false): Boolean {
        val roots = layerTree?.roots ?: return false
        return roots.indices.any { index ->
            val leaf = roots[index] as? ProLayerNode.Layer ?: return@any false
            val participates = leaf.clippingBase != null ||
                (roots.getOrNull(index + 1) as? ProLayerNode.Layer)?.clippingBase == leaf.id
            if (!participates) return@any false
            val layer = layers.getOrNull(indexOfLayerId(leaf.id)) ?: return@any false
            layer.hasPhotoPerspective && (!requireMask || layer.mask != null)
        }
    }

    private fun ProDocument.hasPaintedPhotoPerspective(): Boolean =
        layers.any { it.hasPhotoPerspective && it.paintedMask != null }

    private fun ProDocument.hasFixedPaintedPhotoPerspective(): Boolean =
        layers.any { it.hasPhotoPerspective && it.paintedMask?.attachment?.linked == false }

    private fun ProDocument.hasFrozenPaintedPerspective(): Boolean =
        layers.any { it.hasFrozenPaintedPerspective }

    private fun ProDocument.hasPhotoPerspectiveUnderGroupMask(requirePhotoMask: Boolean = false): Boolean =
        ProLayerPrecision.hasPhotoPerspectiveUnderGroupMask(this, requirePhotoMask)

    private fun ProDocument.hasFeatheredPhotoPerspective(): Boolean =
        layers.any { it.hasPhotoPerspective && (it.mask?.feather ?: 0f) > 0f }

    private fun ProDocument.hasHardContourPhotoPerspective(): Boolean =
        layers.any {
            val mask = it.mask
            it.hasPhotoPerspective && mask != null && mask.feather == 0f &&
                (mask.kind == ProSelectionKind.ELLIPSE || mask.kind == ProSelectionKind.LASSO)
        }

    private fun ProDocument.hasAdvancedPrecision(): Boolean =
        layers.any { it.advancedPrecision != null || it.mask?.anchor?.precision != null }

    private fun JSONObject.readAdvancedPrecision(version: Int, layerKind: ProLayerKind? = null): ProPrecisionTransform? {
        if (!has(ProLayerPrecisionCodec.FIELD)) return null
        require(version >= ADVANCED_PRECISION_VERSION)
        val allowPerspective = when (layerKind) {
            ProLayerKind.IMAGE -> version >= PHOTO_PERSPECTIVE_VERSION && opt("kind") == ProLayerKind.IMAGE.name
            ProLayerKind.SHAPE -> version >= VECTOR_PERSPECTIVE_VERSION
            else -> false
        }
        return ProLayerPrecisionCodec.decode(getJSONObject(ProLayerPrecisionCodec.FIELD), allowPerspective)
    }

    private fun ProDocument.hasGrowShrinkSelectionCoverage(): Boolean =
        layers.any { it.compoundMask?.selection?.hasCoverageGrowShrink == true } ||
            layerTree?.groupMasks?.any { it.selection?.hasCoverageGrowShrink == true } == true ||
            savedSelections.channels.any { it.selection.hasCoverageGrowShrink }

    private fun ProDocument.hasRefinedSelectionCoverage(): Boolean =
        layers.any { it.compoundMask?.selection?.hasCoverageRefinement == true } ||
            layerTree?.groupMasks?.any { it.selection?.hasCoverageRefinement == true } == true ||
            savedSelections.channels.any { it.selection.hasCoverageRefinement }

    private fun ProDocument.hasExtendedSelectionCoverage(): Boolean =
        layers.any { it.compoundMask?.selection?.hasExtendedCoverage == true } ||
            layerTree?.groupMasks?.any { it.selection?.hasExtendedCoverage == true } == true ||
            savedSelections.channels.any { it.selection.hasExtendedCoverage }

    private fun ProDocument.hasSavedSelectionCoverage(): Boolean =
        layers.any { it.compoundMask?.selection?.hasCoverageCombinations == true } ||
            layerTree?.groupMasks?.any { it.selection?.hasCoverageCombinations == true } == true ||
            savedSelections.channels.any { it.selection.hasCoverageCombinations }

    private fun ProDocument.hasGroupedSavedSelection(): Boolean =
        layers.any { it.compoundMask?.selection?.hasGroups == true } ||
            layerTree?.groupMasks?.any { it.selection?.hasGroups == true } == true ||
            savedSelections.channels.any { it.selection.hasGroups }

    private fun ProDocument.hasRefinedSelectionInversion(): Boolean =
        layers.any { it.compoundMask?.selection?.hasRefinedInversion == true } ||
            layerTree?.groupMasks?.any { it.selection?.hasRefinedInversion == true } == true ||
            savedSelections.channels.any { it.selection.hasRefinedInversion }

    private fun ProDocument.hasSelectionInversion(): Boolean =
        layers.any { it.compoundMask?.selection?.hasInversion == true } ||
            layerTree?.groupMasks?.any { it.selection?.hasInversion == true } == true ||
            savedSelections.channels.any { it.selection.hasInversion }

    private fun ProDocument.hasAuthoredRefinement(): Boolean =
        layers.any { it.compoundMask?.selection?.refinement != null } ||
            layerTree?.groupMasks?.any { it.selection?.refinement != null } == true ||
            savedSelections.channels.any { it.selection.refinement != null }

    private fun readSizedCanvas(obj: JSONObject, layers: JSONArray): ProDocument? {
        require(layers.length() == 0 && (obj.get("version") as Number).toDouble() == SIZED_CANVAS_VERSION.toDouble())
        val allowed = setOf("version", "aspect", "sourceAspectRatio", "canvasSize", "sourceCanvasSetup", "background", "layers")
        require(obj.keys().asSequence().all { it in allowed })
        val size = obj.getJSONObject("canvasSize")
        require(size.length() == 2)
        val edges = 1L..ProMath.MAX_EXPORT_EDGE.toLong()
        val canvasSize = ProPixelSize(exactInteger(size.get("width"), edges).toInt(),
            exactInteger(size.get("height"), edges).toInt())
        val sourceRatio = if (obj.has("sourceAspectRatio")) {
            (obj.get("sourceAspectRatio") as Number).toFloat().also { require(ProMath.validSourceAspect(it)) }
        } else null
        return ProDocument(
            aspect = ProAspect.valueOf(obj.getString("aspect")),
            background = ProBackground.valueOf(obj.getString("background")),
            sourceAspectRatio = sourceRatio,
            canvasSize = canvasSize,
            sourceCanvasSetup = obj.canvasSetup()
        ).takeIf(ProMath::valid)
    }

    private fun JSONObject.readBackdropGradient(version: Int): ProBackdropGradient? {
        if (!has(BACKDROP_GRADIENT)) return null
        require(version >= BACKDROP_GRADIENT_VERSION && get("kind") == ProLayerKind.SHAPE.name)
        val encoded = getJSONObject(BACKDROP_GRADIENT)
        require(encoded.length() == 4 && encoded.get("layer") == readHierarchyId(get(LAYER_ID)))
        val argb = Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()
        return ProBackdropGradient(
            exactInteger(encoded.get("startArgb"), argb).toInt(),
            exactInteger(encoded.get("endArgb"), argb).toInt(),
            exactInteger(encoded.get("angle"), 0L..359L).toInt()
        )
    }

    private fun ProLayer.hasTexturedTip(): Boolean =
        brushDynamics.any { it.dynamics.settings.tip != ProBrushTip.SMOOTH }

    private fun ProLayer.hasCubicGradient(): Boolean = cubicPath?.style?.gradientFill != null

    private fun ProLayer.hasBristlesTip(): Boolean =
        brushDynamics.any { it.dynamics.settings.tip == ProBrushTip.BRISTLES }

    private fun ProLayer.hasStylusTilt(): Boolean = brushDynamics.any { it.dynamics.hasStylusTilt }

    private fun ProLayer.hasPaintedStrokeOpacity(): Boolean =
        paintedMask?.coverage?.strokes?.any { it.opacityPercent < 100 } == true

    private fun decode(obj: JSONObject, recoverLegacyRecipe: Boolean): ProDocument? {
        return try {
            val version = obj.optInt("version", -1)
            if (version !in 1..PSD_COPYRIGHT_VERSION) return null
            if (version >= SELECTION_INVERSION_VERSION) {
                exactInteger(obj.get("version"), version.toLong()..version.toLong())
            }
            val oraExternalText = obj.readOraExternalText(version)
            val psdCopyright = obj.readPsdCopyright(version)
            val savedColorRanges = if (version == SAVED_COLOR_RANGES_VERSION ||
                (version > SAVED_COLOR_RANGES_VERSION && obj.has(ProSavedColorRangesCodec.FIELD))) {
                ProSavedColorRangesCodec.decode(obj.getJSONObject(ProSavedColorRangesCodec.FIELD),
                    allowLargeSource = version >= LARGE_COLOR_RANGE_VERSION)
            } else {
                require(!obj.has(ProSavedColorRangesCodec.FIELD))
                ProSavedColorRanges()
            }
            if (version >= BRUSH_STYLUS_TILT_VERSION) {
                exactInteger(obj.get("version"), version.toLong()..version.toLong())
            }
            val array = obj.optJSONArray("layers") ?: return null
            if (version == SIZED_CANVAS_VERSION) return readSizedCanvas(obj, array)
            if (array.length() !in 1..ProMath.MAX_LAYERS) return null
            if (version >= LAYER_TREE_VERSION) {
                require((obj.get("version") as? Number)?.toDouble() == version.toDouble())
            }
            val roots = if (version == LAYER_TREE_VERSION || (version >= COMPOUND_MASK_VERSION && obj.has(LAYER_TREE))) {
                obj.getJSONArray(LAYER_TREE)
            } else {
                require(!obj.has(LAYER_TREE))
                null
            }
            val originalReferences = List(array.length()) { array.getJSONObject(it).readOriginalIdentity(version) }
            if (version == ORIGINAL_IDENTITY_VERSION && originalReferences.none { it != null }) return null
            val authoredRepairs = prepareAuthoredRepairs(array, version)
            val parsedLiquify = readLiquifyRecords(array, version)
            val parsedTone = readLocalToneRecords(array, version)
            validateCubicBudget(array, version)
            val effectIds = validateEffectBudget(array, version)
            val colorRangePixels = validateMaskBudgets(array, roots, version)
            if (version == LARGE_COLOR_RANGE_VERSION && !usesLargeColorRange(colorRangePixels, savedColorRanges)) {
                return null
            }
            val authoredRefinement = version >= AUTHORED_REFINEMENT_VERSION
            val tree = roots?.let {
                readHierarchy(it, array, version >= GROUP_MASK_VERSION, authoredRefinement,
                    allowPassThrough = version >= PASS_THROUGH_GROUP_VERSION,
                    allowVisibility = version >= GROUP_VISIBILITY_VERSION,
                    allowGroupPressure = version >= GROUP_STROKE_PRESSURE_VERSION,
                    version = version, effectIds = effectIds)
            }
            if (version == GROUP_STYLE_MASK_VERSION &&
                tree?.groupEffectStacks?.any { it.hasGroupStyleMask } != true) return null
            if (version == GROUP_FILTER_OPACITY_VERSION &&
                tree?.groupEffectMasks?.any { it.effectId != null } != true) return null
            if (version == GROUP_BEVEL_MASK_VERSION &&
                tree?.groupEffectStacks?.any { it.hasGroupBevelMask } != true) return null
            if (version == GROUP_FILTER_SELECTION_VERSION &&
                tree?.groupEffectMasks?.any { it.selection != null } != true) return null
            if (version == GROUP_FILTER_PLACEMENT_VERSION &&
                tree?.groupEffectMasks?.any { !it.placement.isDefault } != true) return null
            if (version == GROUP_FILTER_MASK_VERSION && tree?.groupEffectMasks.isNullOrEmpty()) return null
            if (version == GROUP_EFFECT_VERSION && tree?.groupEffectStacks.isNullOrEmpty()) return null
            if (version == GROUP_POINT_EFFECT_VERSION &&
                tree?.groupEffectStacks?.any { it.legacyGroupInvert() == null } != true) return null
            if (version == GROUP_POINT_RANGE_VERSION &&
                tree?.groupEffectStacks?.any { it.hasPointRange } != true) return null
            if (version == GROUP_CHANNEL_RANGE_VERSION &&
                tree?.groupEffectStacks?.any { it.hasChannelRange } != true) return null
            if (version == GROUP_INSET_BEVEL_VERSION &&
                tree?.groupEffectStacks?.any { it.hasGroupInsetBevel } != true) return null
            if (version == GROUP_BEVEL_RANGE_VERSION &&
                tree?.groupEffectStacks?.any { it.hasGroupBevelRange } != true) return null
            if (version == GROUP_BEVEL_LIGHT_VERSION &&
                tree?.groupEffectStacks?.any { it.hasGroupBevelLight } != true) return null
            if (version == GROUP_SHADOW_VERSION && tree?.groupEffectStacks?.any { it.hasGroupShadow } != true) return null
            if (version == GROUP_SHADOW_SOFTNESS_VERSION &&
                tree?.groupEffectStacks?.any { it.hasSoftGroupShadow } != true) return null
            if (version == GROUP_SHADOW_COLOR_VERSION &&
                tree?.groupEffectStacks?.any { it.hasColoredGroupShadow } != true) return null
            if (version == GROUP_OUTER_STROKE_VERSION && tree?.groupEffectStacks?.any { it.hasGroupOuterStroke } != true) return null
            if (version == GROUP_STROKE_RANGE_VERSION &&
                tree?.groupEffectStacks?.any { it.hasGroupStrokeRange } != true) return null
            if (version == GROUP_SHADOW_RANGE_VERSION &&
                tree?.groupEffectStacks?.any { it.hasGroupShadowRange } != true) return null
            if (version == GROUP_MASK_VERSION && tree?.groupMasks.isNullOrEmpty()) return null
            if (version == GROUP_MASK_PLACEMENT_VERSION && tree?.groupMasks?.any { !it.placement.isDefault } != true) return null
            if (version == GROUP_MASK_SCALE_VERSION && tree?.groupMasks?.any { it.placement.isScaled } != true) return null
            if (version == GROUP_MASK_ROTATION_VERSION && tree?.groupMasks?.any { it.placement.isRotated } != true) return null
            if (version == GROUP_MASK_CANVAS_EXTENT_VERSION &&
                tree?.groupMasks?.any { it.placement.canvasExtent != null } != true) return null
            if (version == PASS_THROUGH_GROUP_VERSION && tree?.hasPassThroughGroups != true) return null
            if (version == GROUP_VISIBILITY_VERSION && tree?.hasHiddenGroups != true) return null
            fun unit(o: JSONObject, key: String, default: Double, lo: Float, hi: Float): Float {
                val raw = o.optDouble(key, default).toFloat()
                if (!raw.isFinite() || raw < lo || raw > hi) throw IllegalArgumentException(key)
                return raw
            }
            val aspectMin = if (version >= EXTENDED_ASPECT_VERSION) ProMath.MIN_SOURCE_ASPECT else LEGACY_ASPECT_MIN
            val aspectMax = if (version >= EXTENDED_ASPECT_VERSION) ProMath.MAX_SOURCE_ASPECT else LEGACY_ASPECT_MAX
            val layers = (0 until array.length()).map { idx ->
                val o = array.optJSONObject(idx) ?: return null
                val uri = o.optString("uri", "")
                if (uri.length > 4096) return null
                val recipe = o.optString("edits", "")
                val edits = if (recoverLegacyRecipe && recipe.length > EditDocumentCodec.MAX_ENCODED_CHARS) {
                    EditDocumentCodec.recoverProRecipe(recipe, MAX_BYTES)
                } else EditDocumentCodec.decode(recipe)
                if (edits == null) return null
                val layerKind = value(o.optString("kind", ""), ProLayerKind.IMAGE)
                val mask = o.optJSONObject("mask")?.let { json ->
                    val raw = json.optJSONArray("points") ?: JSONArray()
                    if (raw.length() > ProToolMath.MAX_LASSO_POINTS) return null
                    val points = (0 until raw.length()).map { k ->
                        val p = raw.optJSONArray(k) ?: return null
                        if (p.length() != 2) return null
                        BrushPoint(p.optDouble(0, Double.NaN).toFloat(),
                            p.optDouble(1, Double.NaN).toFloat())
                    }
                    ProSelection(
                        kind = value(json.optString("kind", ""), ProSelectionKind.RECTANGLE),
                        centerX = unit(json, "x", .5, 0f, 1f),
                        centerY = unit(json, "y", .5, 0f, 1f),
                        width = unit(json, "width", .6, 0f, 1f),
                        height = unit(json, "height", .6, 0f, 1f),
                        points = points, inverted = json.optBoolean("invert", false),
                        feather = unit(json, "feather", 0.0, 0f, .2f),
                        anchor = if (version >= MASK_ANCHOR_VERSION && json.has("imageAnchor")) {
                            val anchor = json.getJSONObject("imageAnchor")
                            ProMaskAnchor(
                                unit(anchor, "x", Double.NaN, 0f, 1f),
                                unit(anchor, "y", Double.NaN, 0f, 1f),
                                unit(anchor, "scale", Double.NaN, .1f, 2f),
                                unit(anchor, "rotation", Double.NaN, -180f, 180f),
                                unit(anchor, "canvasAspect", Double.NaN, aspectMin, aspectMax),
                                unit(anchor, "imageAspect", Double.NaN, aspectMin, aspectMax),
                                anchor.readAdvancedPrecision(version)
                            )
                        } else null
                    ).takeIf(ProToolMath::valid) ?: return null
                }
                val rawRetouch = o.optJSONArray("retouches") ?: JSONArray()
                if (rawRetouch.length() > ProToolMath.MAX_RETOUCH) return null
                val retouches = (0 until rawRetouch.length()).map { k ->
                    val item = rawRetouch.optJSONObject(k) ?: return null
                    ProRetouchMark(
                        kind = value(item.optString("kind", ""), ProRetouchKind.CLONE),
                        sourceX = unit(item, "sx", .5, 0f, 1f),
                        sourceY = unit(item, "sy", .5, 0f, 1f),
                        targetX = unit(item, "tx", .5, 0f, 1f),
                        targetY = unit(item, "ty", .5, 0f, 1f),
                        radius = unit(item, "radius", .04, .005f, .2f),
                        strength = unit(item, "strength", .85, .1f, 1f)
                    ).takeIf(ProToolMath::valid) ?: return null
                }
                val paintedMask = if (o.has(PAINTED_MASK)) {
                    if (version < PAINTED_MASK_VERSION) return null
                    o.getJSONObject(PAINTED_MASK).readPaintedMask(version)
                } else null
                ProLayer(
                    uri = uri, edits = edits, name = o.optString("name", "").take(42),
                    x = unit(o, "x", .5, 0f, 1f), y = unit(o, "y", .5, 0f, 1f),
                    scale = unit(o, "scale", 1.0, .1f, 2f),
                    opacity = unit(o, "opacity", 1.0, 0f, 1f),
                    visible = o.optBoolean("visible", true),
                    blend = value(o.optString("blend", ""), ProBlend.NORMAL),
                    kind = layerKind,
                    aspect = unit(o, "aspect", 1.0, aspectMin, aspectMax),
                    rotationDegrees = unit(o, "rotate", 0.0, -180f, 180f),
                    mask = mask, retouches = retouches,
                    effect = value(o.optString("effect", ""), ProPixelEffect.NONE),
                    effectAmount = unit(o, "effectAmount", .5, 0f, 1f),
                    sourceSize = when {
                        paintedMask != null || idx in parsedLiquify || idx in parsedTone || authoredRepairs.containsKey(idx to ProAuthoredCloneCodec.FIELD) ||
                            authoredRepairs.containsKey(idx to AUTHORED_HEAL) ->
                            o.getJSONObject("sourceSize").readPaintedSourceSize()
                        version >= PIXEL_GEOMETRY_VERSION -> o.pixelSize("sourceSize")
                        else -> null
                    },
                    sourcePlacement = o.optJSONObject("sourcePlacement")?.let {
                        ProSourcePlacement(it.getString("id"), it.getDouble("x").toFloat(),
                            it.getDouble("y").toFloat(), it.getDouble("scale").toFloat())
                    },
                    layerId = if (version >= LAYER_ID_VERSION && o.has(LAYER_ID)) {
                        o.get(LAYER_ID) as? String ?: return null
                    } else null,
                    paintedMask = paintedMask,
                    compoundMask = if (o.has(COMPOUND_MASK)) {
                        require(version >= COMPOUND_MASK_VERSION)
                        o.getJSONObject(COMPOUND_MASK).readCompoundMask(version)
                    } else null,
                    effectStack = if (o.has(EFFECT_STACK)) o.getJSONObject(EFFECT_STACK).readEffectStack(version)
                        else null,
                    cubicPath = if (o.has(ProCubicPathCodec.FIELD)) {
                        ProCubicPathCodec.decode(o.getJSONObject(ProCubicPathCodec.FIELD), readHierarchyId(o.get(LAYER_ID)),
                            allowGradientFill = version >= CUBIC_GRADIENT_VERSION,
                            allowDifference = version >= CUBIC_DIFFERENCE_VERSION,
                            allowUnion = version >= CUBIC_UNION_VERSION,
                            allowOverlap = version >= CUBIC_OVERLAP_VERSION,
                            allowBooleanGradient = version >= CUBIC_BOOLEAN_GRADIENT_VERSION,
                            allowBooleanDash = version >= CUBIC_BOOLEAN_DASH_VERSION,
                            allowMultiContourBoolean = version >= CUBIC_MULTI_CONTOUR_BOOLEAN_VERSION)
                    } else null,
                    authoredClone = authoredRepairs[idx to ProAuthoredCloneCodec.FIELD]?.decode(),
                    advancedPrecision = o.readAdvancedPrecision(version, layerKind),
                    authoredHeal = authoredRepairs[idx to AUTHORED_HEAL]?.decode(),
                    liquify = parsedLiquify[idx],
                    brushDynamics = if (o.has(ProBrushDynamicsCodec.FIELD)) {
                        require(version >= BRUSH_DYNAMICS_VERSION && o.get("kind") == ProLayerKind.DRAWING.name)
                        ProBrushDynamicsCodec.decode(o.getJSONArray(ProBrushDynamicsCodec.FIELD), edits.creative.strokes,
                            allowTexturedTip = version >= BRUSH_TEXTURE_VERSION,
                            allowStylusTilt = version >= BRUSH_STYLUS_TILT_VERSION,
                            allowBristles = version >= BRUSH_BRISTLES_VERSION)
                    } else emptyList(),
                    backdropGradient = o.readBackdropGradient(version),
                    localTone = parsedTone[idx],
                    originalIdentity = originalReferences[idx],
                    precisionPng16 = when {
                        o.has(TIFF_LAYER) -> {
                            require(version >= TIFF_LAYER_VERSION && !o.has(MANAGED_PNG_LAYER) &&
                                !o.has(VERIFIED_P3_PNG_LAYER) && !o.has(VERIFIED_SRGB_PNG_LAYER) &&
                                o.get("kind") == ProLayerKind.IMAGE.name)
                            ProPrecisionBridge.decodeTiffIdentity(o.getJSONObject(TIFF_LAYER))
                        }
                        o.has(MANAGED_PNG_LAYER) -> {
                            require(version >= MANAGED_PNG_LAYER_VERSION &&
                                !o.has(VERIFIED_SRGB_PNG_LAYER) && !o.has(VERIFIED_P3_PNG_LAYER) &&
                                o.get("kind") == ProLayerKind.IMAGE.name)
                            ProPrecisionBridge.decodeManagedIdentity(o.getJSONObject(MANAGED_PNG_LAYER))
                        }
                        o.has(VERIFIED_SRGB_PNG_LAYER) -> {
                            require(version >= VERIFIED_SRGB_PNG_LAYER_VERSION &&
                                !o.has(VERIFIED_P3_PNG_LAYER) && o.get("kind") == ProLayerKind.IMAGE.name)
                            ProPrecisionBridge.decodeIdentity(o.getJSONObject(VERIFIED_SRGB_PNG_LAYER), RegularWorkingProfile.SRGB)
                        }
                        o.has(VERIFIED_P3_PNG_LAYER) -> {
                            require(version >= VERIFIED_P3_PNG_LAYER_VERSION && o.get("kind") == ProLayerKind.IMAGE.name)
                            ProPrecisionBridge.decodeIdentity(o.getJSONObject(VERIFIED_P3_PNG_LAYER), RegularWorkingProfile.DISPLAY_P3)
                        }
                        else -> null
                    }
                )
            }
            if (version <= MIRRORED_LINKED_FILTER_RANGE_VERSION &&
                (version == MIRRORED_LINKED_FILTER_RANGE_VERSION) !=
                layers.any { it.hasMirroredLinkedEffectMaskBase }) return null
            if (version < LINKED_FILTER_RANGE_VERSION) {
                val disabledFilterMask = layers.any { it.hasDisabledFilterMask }
                if (disabledFilterMask != (version == DISABLED_FILTER_MASK_VERSION)) return null
                val reducedPhotoMask = layers.any { (it.paintedMask?.density ?: 255) != 255 }
                if (!disabledFilterMask && reducedPhotoMask != (version == PHOTO_MASK_DENSITY_VERSION)) return null
                if (!disabledFilterMask && !reducedPhotoMask) {
                    val mirroredFixedRange = layers.any { it.hasMirroredFixedEffectMaskBase }
                    if (mirroredFixedRange != (version == MIRRORED_FIXED_FILTER_RANGE_VERSION)) return null
                    val rotatedFixedRange = layers.any { it.hasRotatedFixedEffectMaskBase }
                    if (!mirroredFixedRange && rotatedFixedRange != (version == ROTATED_FIXED_FILTER_RANGE_VERSION)) return null
                }
            }
            if (version in LAYER_ID_VERSION until SAVED_SELECTION_VERSION && layers.none { it.layerId != null }) return null
            if (version == BRUSH_DYNAMICS_VERSION && layers.none { it.brushDynamics.isNotEmpty() }) return null
            if (version == BACKDROP_GRADIENT_VERSION && layers.none { it.backdropGradient != null }) return null
            if (version == BRUSH_TEXTURE_VERSION && layers.none { it.hasTexturedTip() }) return null
            if (version == BRUSH_STYLUS_TILT_VERSION && layers.none { it.hasStylusTilt() }) return null
            if (version == BRUSH_BRISTLES_VERSION && layers.none { it.hasBristlesTip() }) return null
            if (version == CUBIC_GRADIENT_VERSION && layers.none { it.hasCubicGradient() }) return null
            if (version == PAINTED_MASK_VERSION && layers.none { it.paintedMask != null }) return null
            if (version == COMPOUND_MASK_VERSION && layers.none { it.compoundMask != null }) return null
            val savedSelections = if (version == SAVED_SELECTION_VERSION ||
                (version >= GROUP_MASK_VERSION && obj.has(SAVED_SELECTIONS))) {
                ProSavedSelectionsCodec.decode(obj.getJSONObject(SAVED_SELECTIONS), authoredRefinement,
                    allowInversion = version >= SELECTION_INVERSION_VERSION,
                    allowRefinedInversion = version >= REFINED_SELECTION_INVERSION_VERSION,
                    allowGroup = version >= GROUPED_SAVED_SELECTION_VERSION,
                    allowCoverage = version >= SAVED_SELECTION_COVERAGE_VERSION,
                    allowExtendedCoverage = version >= EXTENDED_SELECTION_COVERAGE_VERSION,
                    allowCoverageFeather = version >= FEATHER_SELECTION_COVERAGE_VERSION,
                    allowCoverageGrowShrink = version >= GROW_SHRINK_SELECTION_COVERAGE_VERSION).also {
                    require(it.channels.isNotEmpty())
                }
            } else {
                require(!obj.has(SAVED_SELECTIONS))
                ProSavedSelections()
            }
            val sourceAspectRatio = if (version >= EXTENDED_ASPECT_VERSION && obj.has("sourceAspectRatio")) {
                unit(obj, "sourceAspectRatio", Double.NaN, ProMath.MIN_SOURCE_ASPECT, ProMath.MAX_SOURCE_ASPECT)
            } else null
            ProDocument(layers,
                value(obj.optString("aspect", ""), ProAspect.SQUARE),
                value(obj.optString("background", ""), ProBackground.WHITE),
                sourceAspectRatio,
                if (version >= PIXEL_GEOMETRY_VERSION) obj.pixelSize("canvasSize") else null,
                obj.canvasSetup(),
                obj.optJSONArray("linkedFinishes")?.let { items ->
                    require(items.length() <= ProMath.MAX_LINKED_FINISHES)
                    List(items.length()) { NativeWorkCodec.decodeFinish(items.getJSONObject(it)) }
                }.orEmpty(), tree, savedSelections, savedColorRanges,
                oraExternalText = oraExternalText, psdCopyright = psdCopyright)
                .takeIf { ProMath.valid(it) &&
                    (version >= GROUP_FREEHAND_MASK_VERSION ||
                        !ProLayerPrecision.hasGroupedFreehandPhotoPerspective(it)) &&
                    (version != GROUP_FREEHAND_MASK_VERSION ||
                        ProLayerPrecision.hasGroupedFreehandPhotoPerspective(it)) &&
                    (version != GROW_SHRINK_SELECTION_COVERAGE_VERSION || it.hasGrowShrinkSelectionCoverage()) &&
                    (version != FEATHER_SELECTION_COVERAGE_VERSION || it.hasRefinedSelectionCoverage()) &&
                    (version != EXTENDED_SELECTION_COVERAGE_VERSION || it.hasExtendedSelectionCoverage()) &&
                    (version != SAVED_SELECTION_COVERAGE_VERSION || it.hasSavedSelectionCoverage()) &&
                    (version != GROUPED_SAVED_SELECTION_VERSION || it.hasGroupedSavedSelection()) &&
                    (version != REFINED_SELECTION_INVERSION_VERSION || it.hasRefinedSelectionInversion()) &&
                    (version != SELECTION_INVERSION_VERSION || it.hasSelectionInversion()) &&
                    (version != AUTHORED_REFINEMENT_VERSION || it.hasAuthoredRefinement()) &&
                    (version != ADVANCED_PRECISION_VERSION || it.hasAdvancedPrecision()) &&
                    (version != VECTOR_PERSPECTIVE_VERSION || it.hasVectorPerspective()) &&
                    (version != PHOTO_PERSPECTIVE_VERSION || it.hasPhotoPerspective()) &&
                    (version >= MASKED_PHOTO_PERSPECTIVE_VERSION || !it.hasMaskedPhotoPerspective()) &&
                    (version != MASKED_PHOTO_PERSPECTIVE_VERSION || it.hasMaskedPhotoPerspective()) &&
                    (version >= HARD_CONTOUR_PHOTO_PERSPECTIVE_VERSION || !it.hasHardContourPhotoPerspective()) &&
                    (version != HARD_CONTOUR_PHOTO_PERSPECTIVE_VERSION || it.hasHardContourPhotoPerspective()) &&
                    (version >= CLIPPED_PHOTO_PERSPECTIVE_VERSION || !it.hasClippedPhotoPerspective()) &&
                    (version != CLIPPED_PHOTO_PERSPECTIVE_VERSION || it.hasClippedPhotoPerspective()) &&
                    (version >= FEATHERED_PHOTO_PERSPECTIVE_VERSION || !it.hasFeatheredPhotoPerspective()) &&
                    (version != FEATHERED_PHOTO_PERSPECTIVE_VERSION || it.hasFeatheredPhotoPerspective()) &&
                    (version >= MASKED_CLIPPED_PHOTO_PERSPECTIVE_VERSION || !it.hasClippedPhotoPerspective(requireMask = true)) &&
                    (version != MASKED_CLIPPED_PHOTO_PERSPECTIVE_VERSION || it.hasClippedPhotoPerspective(requireMask = true)) &&
                    (version >= GROUP_MASK_PHOTO_PERSPECTIVE_VERSION || !it.hasPhotoPerspectiveUnderGroupMask()) &&
                    (version != GROUP_MASK_PHOTO_PERSPECTIVE_VERSION || it.hasPhotoPerspectiveUnderGroupMask()) &&
                    (version >= OWNED_AND_GROUP_MASK_PHOTO_PERSPECTIVE_VERSION ||
                        !it.hasPhotoPerspectiveUnderGroupMask(requirePhotoMask = true)) &&
                    (version != OWNED_AND_GROUP_MASK_PHOTO_PERSPECTIVE_VERSION ||
                        it.hasPhotoPerspectiveUnderGroupMask(requirePhotoMask = true)) &&
                    (version >= EXTENDED_GROUP_PAINTED_PHOTO_PERSPECTIVE_VERSION ||
                        !ProLayerPrecision.hasExtendedGroupPaintedPhotoPerspective(it)) &&
                    (version != EXTENDED_GROUP_PAINTED_PHOTO_PERSPECTIVE_VERSION ||
                        ProLayerPrecision.hasExtendedGroupPaintedPhotoPerspective(it)) &&
                    (version >= GROUP_PAINTED_PHOTO_PERSPECTIVE_VERSION ||
                        !ProLayerPrecision.hasPaintedPhotoPerspectiveInGroup(it)) &&
                    (version != GROUP_PAINTED_PHOTO_PERSPECTIVE_VERSION ||
                        ProLayerPrecision.hasPaintedPhotoPerspectiveInGroup(it)) &&
                    (version >= PAINTED_PHOTO_PERSPECTIVE_VERSION || !it.hasPaintedPhotoPerspective()) &&
                    (version != PAINTED_PHOTO_PERSPECTIVE_VERSION || it.hasPaintedPhotoPerspective()) &&
                    (version >= FIXED_PAINTED_PHOTO_PERSPECTIVE_VERSION || !it.hasFixedPaintedPhotoPerspective()) &&
                    (version != FIXED_PAINTED_PHOTO_PERSPECTIVE_VERSION || it.hasFixedPaintedPhotoPerspective()) &&
                    (version != FROZEN_PAINTED_PERSPECTIVE_VERSION || it.hasFrozenPaintedPerspective()) &&
                    (version >= GROUP_FROZEN_MASK_VERSION || !ProLayerPrecision.hasFrozenPaintedPerspectiveInGroup(it)) &&
                    (version != GROUP_FROZEN_MASK_VERSION || ProLayerPrecision.hasFrozenPaintedPerspectiveInGroup(it)) &&
                    (version >= MASKED_GROUP_FROZEN_MASK_VERSION ||
                        !ProLayerPrecision.hasFrozenPaintedPerspectiveUnderGroupMask(it)) &&
                    (version != MASKED_GROUP_FROZEN_MASK_VERSION ||
                        ProLayerPrecision.hasFrozenPaintedPerspectiveUnderGroupMask(it)) &&
                    (version >= NESTED_GROUP_PHOTO_PERSPECTIVE_VERSION ||
                        !ProLayerPrecision.hasNestedMaskedOrFeatheredPhotoPerspective(it)) &&
                    (version != NESTED_GROUP_PHOTO_PERSPECTIVE_VERSION ||
                        ProLayerPrecision.hasNestedMaskedOrFeatheredPhotoPerspective(it)) &&
                    (version >= GROUP_ELLIPSE_PHOTO_PERSPECTIVE_VERSION ||
                        !ProLayerPrecision.hasGroupedEllipsePhotoPerspective(it)) &&
                    (version != GROUP_ELLIPSE_PHOTO_PERSPECTIVE_VERSION ||
                        ProLayerPrecision.hasGroupedEllipsePhotoPerspective(it)) &&
                    (version >= GROUP_FEATHERED_PHOTO_PERSPECTIVE_VERSION ||
                        !ProLayerPrecision.hasFeatheredPhotoPerspectiveInGroup(it)) &&
                    (version != GROUP_FEATHERED_PHOTO_PERSPECTIVE_VERSION ||
                        ProLayerPrecision.hasFeatheredPhotoPerspectiveInGroup(it)) &&
                    (version != TIFF_LAYER_VERSION ||
                        it.layers.any { layer -> layer.precisionPng16?.isTiffSource == true }) &&
                    (version != MANAGED_PNG_LAYER_VERSION ||
                        it.layers.any { layer -> layer.precisionPng16?.hasManagedProfile == true }) &&
                    (version != VERIFIED_P3_PNG_LAYER_VERSION ||
                        it.layers.any { layer -> layer.precisionPng16?.profile == RegularWorkingProfile.DISPLAY_P3 }) &&
                    (version != VERIFIED_SRGB_PNG_LAYER_VERSION ||
                        it.layers.any { layer -> layer.precisionPng16?.profile == RegularWorkingProfile.SRGB }) }
        } catch (_: Exception) { null }
    }

    data class SavedProject(
        val document: ProDocument,
        val resetDocument: ProDocument,
        val linkedWork: NativeManifestRef? = null
    )

    internal fun encodeProject(document: ProDocument, resetDocument: ProDocument?): ByteArray {
        val encoded = encode(document)
        if (resetDocument == null || resetDocument == document) return encoded.toByteArray(Charsets.UTF_8)
        val baseline = if (resetDocument.layers.isEmpty()) {
            require(resetDocument.layerTree == null && resetDocument.savedSelections.channels.isEmpty() &&
                resetDocument.savedColorRanges.ranges.isEmpty() && resetDocument.oraExternalText == null &&
                resetDocument.psdCopyright == null)
            JSONObject().apply {
                put("empty", true)
                put("aspect", resetDocument.aspect.name)
                put("background", resetDocument.background.name)
                resetDocument.sourceAspectRatio?.let { put("sourceAspectRatio", it.toDouble()) }
                resetDocument.canvasSize?.let { put("canvasSize", it.toJson()) }
                resetDocument.sourceCanvasSetup?.let { put("sourceCanvasSetup", it.toJson()) }
            }
        } else JSONObject(encode(resetDocument))
        // The optional field leaves the existing root document and codec version intact.
        return JSONObject(encoded).put(RESET_DOCUMENT, baseline).toString().toByteArray(Charsets.UTF_8)
            .also { if (it.size > MAX_PROJECT_BYTES) throw ProjectTooLarge() }
    }

    internal fun decodeProject(data: String): SavedProject? {
        if (data.length > MAX_PROJECT_BYTES) return null
        return try {
            JsonReader(StringReader(data)).use { reader ->
                reader.isLenient = true
                val document = readProjectObject(reader, allowLegacyTrailing = true) ?: return null
                if ((document.usesStrictEnvelopeWire() ||
                    document.optJSONObject(RESET_DOCUMENT)?.usesStrictEnvelopeWire() == true) &&
                    data.toByteArray(Charsets.UTF_8).size > MAX_PROJECT_BYTES) return null
                decodeProject(document, data.length)
            }
        } catch (_: Exception) { null }
    }

    private fun decodeProject(json: JSONObject, encodedChars: Int): SavedProject? {
        if (encodedChars > MAX_PROJECT_BYTES) return null
        val resetValue = json.remove(RESET_DOCUMENT)
        val reset = resetValue as? JSONObject
        if (json.usesStrictEnvelopeWire() || reset?.usesStrictEnvelopeWire() == true) {
            if (resetValue != null && reset == null) return null
            if (json.toString().toByteArray(Charsets.UTF_8).size > MAX_BYTES ||
                reset?.toString()?.toByteArray(Charsets.UTF_8)?.size?.let { it > MAX_BYTES } == true) return null
        }
        if (encodedChars > MAX_BYTES) {
            if (reset == null || json.toString().length > MAX_BYTES ||
                reset.toString().length > MAX_BYTES
            ) return null
        }
        val document = decode(json, recoverLegacyRecipe = true) ?: return null
        val baseline = reset?.let {
            if (it.optBoolean("empty")) {
                if (it.usesLayerHierarchy() || it.usesSubjectWire() || it.usesEffectWire() ||
                    it.usesSizedCanvasWire() || it.usesAuthoredRefinementWire() || it.usesCubicWire() || it.usesAuthoredRepairWire() || it.usesPrecisionWire() || it.usesColorRangeWire() || it.usesLiquifyWire() || it.usesLocalToneWire() || it.usesMaskAttachmentWire() || it.usesBrushDynamicsWire() ||
                    it.usesBackdropGradientWire() || it.usesImportedPixelMaskWire() ||
                    it.usesSelectionInversionWire() || it.usesPaintedStrokeOpacityWire() || it.usesOriginalIdentityWire() ||
                    it.usesSavedColorRangesWire() || it.usesPaintedStrokePressureWire() || it.usesMaskStrokeFlowWire() ||
                    it.usesPaintedLinkedSelectionWire() || it.usesPhotoMaskDensityWire() ||
                    it.usesOraExternalTextWire() || it.usesPsdCopyrightWire()) return null
                ProDocument(
                    aspect = value(it.optString("aspect"), ProAspect.SQUARE),
                    background = value(it.optString("background"), ProBackground.WHITE),
                    sourceAspectRatio = it.optDouble("sourceAspectRatio").toFloat()
                        .takeIf(ProMath::validSourceAspect),
                    canvasSize = runCatching { it.pixelSize("canvasSize") }.getOrNull(),
                    sourceCanvasSetup = it.canvasSetup()
                )
            } else decode(it, recoverLegacyRecipe = true)
        }
        if (baseline == null && reset != null &&
            json.optInt("version", -1) in setOf(DISPLACEMENT_RANGE_VERSION, PSD_COPYRIGHT_VERSION)) return null
        if (baseline == null && reset?.let {
                it.usesLayerHierarchy() || it.has(SAVED_SELECTIONS) || it.usesSubjectWire() ||
                    it.usesEffectWire() || it.usesSizedCanvasWire() || it.usesAuthoredRefinementWire() || it.usesCubicWire() || it.usesAuthoredRepairWire() || it.usesPrecisionWire() || it.usesColorRangeWire() || it.usesLiquifyWire() || it.usesLocalToneWire() || it.usesMaskAttachmentWire() ||
                    it.usesBrushDynamicsWire() || it.usesBackdropGradientWire() ||
                    it.usesImportedPixelMaskWire() || it.usesPaintedStrokeOpacityWire() || it.usesOriginalIdentityWire() ||
                    it.usesSavedColorRangesWire() || it.usesPaintedStrokePressureWire() || it.usesMaskStrokeFlowWire() ||
                    it.usesSelectionInversionWire() || it.usesPaintedLinkedSelectionWire() || it.usesPhotoMaskDensityWire() ||
                    it.usesOraExternalTextWire() || it.usesPsdCopyrightWire()
            } == true) return null
        // A legacy or unreadable optional baseline must never clear the user's saved work.
        return SavedProject(document, baseline ?: document)
    }

    private fun dir(context: Context): File = File(context.filesDir, DIR).also { it.mkdirs() }
    private data class ProjectPath(val name: String, val base: File) {
        val backup: File get() = File(base.path + ".bak")
        fun exists(): Boolean = base.exists() || backup.isFile || NamedProjectIdentity.hasPendingPublication(base)
    }

    private fun projectPath(context: Context, name: String): ProjectPath? {
        val legacy = name.trim().replace(whitespace, " ").take(32)
            .toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8)
        val canonical = legacy.trimEnd()
        if (canonical.isBlank()) return null
        val directory = dir(context)
        fun path(storedName: String): ProjectPath {
            val id = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(storedName.toByteArray(Charsets.UTF_8))
            return ProjectPath(storedName, File(directory, "$id.gzpro"))
        }
        // Old names truncated at a space may still exist in the project list.
        if (name.length == 32 && name.endsWith(' ') && name.dropLast(1) == canonical) {
            path(name).takeIf { it.exists() }?.let { return it }
        }
        val current = path(canonical)
        return if (current.exists() || canonical == legacy) current
            else path(legacy).takeIf { it.exists() } ?: current
    }
    @Synchronized fun names(context: Context): List<String> {
        NamedProjectIdentity.recoverDirectory(dir(context), ".gzpro", projectReadLimit())
        return dir(context).listFiles()?.mapNotNull {
            if (!it.isFile) return@mapNotNull null
            // Both legacy backups and unresolved publication markers retain a slot.
            val filename = it.name.removeSuffix(".bak").removeSuffix(".save-pending")
            val stem = filename.takeIf { name -> name.endsWith(".gzpro") }
                ?.removeSuffix(".gzpro") ?: return@mapNotNull null
            try {
                String(Base64.getUrlDecoder().decode(stem), Charsets.UTF_8)
            } catch (_: Exception) { null }
        }?.distinct()?.sortedBy { it.lowercase() } ?: emptyList()
    }

    internal sealed interface SaveResult {
        data class Saved(val name: String) : SaveResult
        data class Exists(val name: String) : SaveResult
        data object TooLarge : SaveResult
        data object Failed : SaveResult
    }

    fun save(
        context: Context,
        name: String,
        document: ProDocument,
        resetDocument: ProDocument? = null
    ): Boolean = writeProject(context, name, document, resetDocument, null, true, null) is ProjectSaveResult.Saved

    internal fun saveProject(context: Context, name: String, document: ProDocument,
        resetDocument: ProDocument?, replaceName: String?): SaveResult =
        when (val result = writeProject(context, name, document, resetDocument, replaceName, false, null)) {
            is ProjectSaveResult.Saved -> SaveResult.Saved(result.project.name)
            is ProjectSaveResult.Exists -> SaveResult.Exists(result.project.name)
            is ProjectSaveResult.Rejected -> if (result.reason == ProjectSaveFailure.TOO_LARGE)
                SaveResult.TooLarge else SaveResult.Failed
        }

    fun saveNamed(context: Context, intent: ProjectSaveIntent,
        document: ProDocument, resetDocument: ProDocument? = null): ProjectSaveResult =
        writeProject(context, intent.requestedName, document, resetDocument, null, true, intent)

    internal fun saveLinkedNamed(
        context: Context, intent: ProjectSaveIntent, document: ProDocument,
        resetDocument: ProDocument?, linkedWork: NativeManifestRef
    ): ProjectSaveResult =
        writeProject(context, intent.requestedName, document, resetDocument, null, true, intent, linkedWork)

    @Synchronized private fun writeProject(context: Context, name: String, document: ProDocument,
        resetDocument: ProDocument?, replaceName: String?, replaceAny: Boolean,
        intent: ProjectSaveIntent?, linkedWork: NativeManifestRef? = null): ProjectSaveResult {
        if (!ProMath.valid(document) || (linkedWork == null && document.linkedFinishes.isNotEmpty()) ||
            resetDocument?.let {
                if (it.layers.isEmpty()) it.layerTree != null || it.savedSelections.channels.isNotEmpty() ||
                    it.savedColorRanges.ranges.isNotEmpty() || it.oraExternalText != null || it.psdCopyright != null
                else !ProMath.valid(it)
            } == true)
            return ProjectSaveResult.Rejected(ProjectSaveFailure.INVALID_DOCUMENT)
        if (intent?.expectedProject?.kind?.let { it != ProjectKind.PRO } == true)
            return ProjectSaveResult.Rejected(ProjectSaveFailure.TARGET_CHANGED)
        return try {
            val target = projectPath(context, name)
                ?: return ProjectSaveResult.Rejected(ProjectSaveFailure.INVALID_NAME)
            NamedProjectIdentity.recoverPublication(target.base, projectReadLimit())
            val exists = target.exists()
            val current = if (exists) NamedProjectIdentity.reference(context, ProjectKind.PRO,
                target.name, NamedProjectIdentity.fileVersion(target.base, projectReadLimit())
                    ?: return ProjectSaveResult.Rejected(ProjectSaveFailure.STORAGE_FAILURE)) else null
            if (intent != null) NamedProjectIdentity.authorize(ProjectKind.PRO, intent, current)
                ?.let { return it }
            else if (current != null && !replaceAny && replaceName != target.name)
                return ProjectSaveResult.Exists(current)
            if (!exists && names(context).size >= MAX_SAVED)
                return ProjectSaveResult.Rejected(ProjectSaveFailure.FULL)
            val nativePayload = encodeProject(document, resetDocument)
            if (nativePayload.size.toLong() > projectReadLimit())
                return ProjectSaveResult.Rejected(ProjectSaveFailure.TOO_LARGE)
            val payload = linkedWork?.let(NativeWorkCodec::namedBytes) ?: nativePayload
            val identity = current?.id ?: NamedProjectIdentity.reserve(context, ProjectKind.PRO,
                target.name, payloadExists = false)
            val version = NamedProjectIdentity.publish(target.base, payload, projectReadLimit())
            ProjectSaveResult.Saved(NamedProjectRef(ProjectKind.PRO, identity, target.name, version))
        } catch (_: ProCubicPathCodec.InvalidBooleanDashOutline) {
            ProjectSaveResult.Rejected(ProjectSaveFailure.INVALID_DOCUMENT)
        } catch (_: ProjectTooLarge) {
            ProjectSaveResult.Rejected(ProjectSaveFailure.TOO_LARGE)
        } catch (_: OutOfMemoryError) {
            ProjectSaveResult.Rejected(ProjectSaveFailure.TOO_LARGE)
        } catch (_: Exception) {
            ProjectSaveResult.Rejected(ProjectSaveFailure.STORAGE_FAILURE)
        }
    }

    @Synchronized fun loadNamed(context: Context, name: String): NamedProject<SavedProject>? = try {
        val target = projectPath(context, name)
        if (target == null) null else {
            NamedProjectIdentity.readPayload(target.base, projectReadLimit()) { input, length ->
                readProject(context, input, length)
            }?.let { loaded ->
                NamedProject(NamedProjectIdentity.reference(context, ProjectKind.PRO,
                    target.name, loaded.version), loaded.content)
            }
        }
    } catch (_: OutOfMemoryError) { null } catch (_: Exception) { null }

    /** Resolve only the selected row without decoding its editable recipe. */
    @Synchronized fun deletionTarget(context: Context, name: String): NamedProjectRef? {
        return try {
            val target = projectPath(context, name) ?: return null
            readDeletionTarget(context, target)
        } catch (_: Exception) { null }
    }

    private fun readDeletionTarget(context: Context, target: ProjectPath): NamedProjectRef? {
        val base = target.base
        val stage = File(base.path + ".new")
        // Recovery can remove transaction files. A non-regular occupant is an
        // obstruction, even when it is an empty directory or a symlink.
        val transactionBases = listOf(base, File(base.path + ".save-pending"),
            File(base.path + ".save-previous"))
        for (file in transactionBases) {
            for (path in listOf(file, File(file.path + ".bak"), File(file.path + ".new"))) {
                val nio = path.toPath()
                if (!Files.notExists(nio, NOFOLLOW_LINKS) && !Files.isRegularFile(nio, NOFOLLOW_LINKS))
                    return null
            }
        }
        NamedProjectIdentity.recoverPublication(base, MAX_PROJECT_BYTES.toLong())
        if (!base.isFile && !target.backup.isFile) return null

        val version = ProjectAtomicFile(base).openRead().use { source ->
            // A failed legacy backup promotion must not leave two possible
            // versions, or a backup which could resurrect a deleted record.
            if (!Files.isRegularFile(base.toPath(), NOFOLLOW_LINKS) ||
                !Files.notExists(target.backup.toPath(), NOFOLLOW_LINKS) ||
                !Files.notExists(stage.toPath(), NOFOLLOW_LINKS) ||
                NamedProjectIdentity.hasPendingPublication(base)
            ) return null

            val length = source.channel.size()
            var remaining = length
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(8192)
            // The selected on-disk length bounds IO. Empty and oversized files
            // still get exact versions without allocating for the full file.
            while (remaining > 0) {
                val count = source.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (count <= 0) return null
                digest.update(buffer, 0, count)
                remaining -= count
            }
            if (source.read() != -1 || source.channel.size() != length) return null
            digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }
        return NamedProjectIdentity.reference(context, ProjectKind.PRO, target.name, version)
    }

    @Synchronized fun deleteNamed(context: Context, expected: NamedProjectRef): Boolean {
        if (expected.kind != ProjectKind.PRO) return false
        return try {
            val target = projectPath(context, expected.name) ?: return false
            if (readDeletionTarget(context, target) != expected) return false
            // Recovery above left one authoritative file. One unlink commits
            // deletion without removing only part of a recoverable transaction.
            Files.delete(target.base.toPath())
            if (!Files.notExists(target.base.toPath(), NOFOLLOW_LINKS) || target.exists()) return false
            NamedProjectIdentity.forget(context, ProjectKind.PRO, target.name)
            true
        } catch (_: Exception) { false }
    }

    fun load(context: Context, name: String): ProDocument? = loadProject(context, name)?.document

    @Synchronized internal fun loadProject(context: Context, name: String): SavedProject? {
        val target = projectPath(context, name) ?: return null
        val base = target.base
        try { NamedProjectIdentity.recoverPublication(base, projectReadLimit()) }
        catch (_: Exception) { return null }
        val backup = target.backup
        // Fail before allocating strings or reading hostile oversize projects.
        // On legacy backup-only recovery AtomicFile will rename the backup to base.
        val recoverable = if (backup.exists()) backup else base
        if (!recoverable.isFile || recoverable.length() > projectReadLimit()) return null
        val atomic = AtomicFile(base)
        return try {
            atomic.openRead().use { input ->
                val length = input.channel.size()
                if (length !in 1L..projectReadLimit()) return null
                readProject(context, input, length)
            }
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parse saved JSON through a small reader buffer. JSONTokener grows a UTF-16
     * builder around each escaped recipe and can transiently need several times
     * the file budget even though the recipe itself is readable.
     */
    private fun readProject(context: Context, input: InputStream, length: Long): SavedProject? {
        val bounded = object : FilterInputStream(input) {
            private var remaining = length
            override fun read(): Int {
                val value = input.read()
                if (remaining == 0L) {
                    if (value != -1) throw IOException("Project grew while reading")
                    return -1
                }
                if (value == -1) throw IOException("Truncated project")
                remaining--
                return value
            }
            override fun read(bytes: ByteArray, offset: Int, count: Int): Int {
                if (count == 0) return 0
                if (remaining == 0L) return read()
                val read = input.read(bytes, offset, minOf(count.toLong(), remaining).toInt())
                if (read == -1) throw IOException("Truncated project")
                remaining -= read
                return read
            }
        }
        var chars = 0
        val counted = object : FilterReader(bounded.reader(Charsets.UTF_8)) {
            override fun read(buffer: CharArray, offset: Int, count: Int): Int =
                super.read(buffer, offset, count).also { if (it > 0) chars += it }
        }
        return JsonReader(counted).use { reader ->
            val json = readProjectObject(reader) ?: return null
            if (json.has(NativeWorkCodec.NAMED_TAG)) {
                val manifest = NativeWorkCodec.namedManifest(json) ?: return null
                return NativeWorkStore.readLinkedPro(context, manifest)
            }
            decodeProject(json, chars)
        }
    }

    @Synchronized
    internal fun namedManifests(context: Context): Set<NativeManifestRef>? = try {
        names(context).mapNotNullTo(mutableSetOf()) { name ->
            val path = projectPath(context, name) ?: throw IOException("Invalid Pro project path")
            if (NamedProjectIdentity.hasPendingPublication(path.base) || path.backup.exists())
                throw IOException("Unresolved Pro project publication")
            NativeWorkCodec.peekManifest(path.base)
        }
    } catch (_: Exception) { null }

    private fun JSONObject.usesLayerHierarchy(): Boolean =
        has(LAYER_TREE) || optInt("version", -1) in setOf(
            LAYER_TREE_VERSION, PASS_THROUGH_GROUP_VERSION, GROUP_VISIBILITY_VERSION, GROUP_STROKE_PRESSURE_VERSION,
            GROUP_EFFECT_VERSION, GROUP_POINT_EFFECT_VERSION, GROUP_POINT_RANGE_VERSION, GROUP_CHANNEL_RANGE_VERSION,
            GROUP_INSET_BEVEL_VERSION, GROUP_BEVEL_LIGHT_VERSION, GROUP_SHADOW_VERSION, GROUP_PIXEL_BASE_VERSION,
            GROUP_OUTER_STROKE_VERSION, GROUP_SHADOW_SOFTNESS_VERSION, GROUP_SHADOW_COLOR_VERSION,
            GROUP_ELLIPSE_PHOTO_PERSPECTIVE_VERSION, GROUP_MASK_CANVAS_EXTENT_VERSION,
            NESTED_GROUP_PHOTO_PERSPECTIVE_VERSION, PAINTED_PHOTO_PERSPECTIVE_VERSION,
            FIXED_PAINTED_PHOTO_PERSPECTIVE_VERSION, GROUP_BEVEL_RANGE_VERSION,
            GROUP_PAINTED_PHOTO_PERSPECTIVE_VERSION, EXTENDED_GROUP_PAINTED_PHOTO_PERSPECTIVE_VERSION,
            GROUP_STROKE_RANGE_VERSION, GROUP_SHADOW_RANGE_VERSION, GROUP_FROZEN_MASK_VERSION,
            MASKED_GROUP_FROZEN_MASK_VERSION, GROUP_FILTER_MASK_VERSION, GROUP_FILTER_PLACEMENT_VERSION,
            GROUP_FILTER_SELECTION_VERSION, GROUP_BEVEL_MASK_VERSION,
            GROUP_FREEHAND_MASK_VERSION, GROUP_FILTER_OPACITY_VERSION, GROUP_STYLE_MASK_VERSION)

    private fun JSONObject.usesSizedCanvasWire(): Boolean = optInt("version", -1) == SIZED_CANVAS_VERSION

    private fun JSONObject.usesAuthoredRefinementWire(): Boolean = optInt("version", -1) == AUTHORED_REFINEMENT_VERSION

    private fun JSONObject.usesSubjectWire(): Boolean {
        if (optInt("version", -1) in setOf(
                SUBJECT_MASK_VERSION, SUBJECT_DEFRINGE_VERSION, SUBJECT_OPACITY_VERSION,
                SUBJECT_MATTE_REFINEMENT_VERSION, NATIVE_SUBJECT_COVERAGE_VERSION
            )) return true
        val layers = optJSONArray("layers") ?: return false
        return (0 until layers.length()).any { index ->
            layers.optJSONObject(index)?.optJSONObject(PAINTED_MASK)?.has(ProSubjectMatteCodec.FIELD) == true
        }
    }

    private val ProLayer.hasDisabledFilterMask: Boolean
        get() = effectStack?.effects?.any { it.paintedMask?.enabled == false } == true

    private fun JSONObject.usesEffectWire(): Boolean {
        if (optInt("version", -1) in setOf(
                EFFECT_STACK_VERSION, FILTER_MASK_VERSION, INSET_BEVEL_VERSION, CONDITIONAL_EFFECT_VERSION,
                CHANNEL_EFFECT_RANGE_VERSION, FILTER_STROKE_PRESSURE_VERSION, FILTER_STROKE_OPACITY_VERSION,
                DISPLACEMENT_VERSION, FILTER_REFINED_RANGE_VERSION, FIXED_FILTER_RANGE_VERSION,
                ROTATED_FIXED_FILTER_RANGE_VERSION, MIRRORED_FIXED_FILTER_RANGE_VERSION, DISABLED_FILTER_MASK_VERSION,
                LINKED_FILTER_RANGE_VERSION, VERTICAL_DISPLACEMENT_VERSION, BEVEL_REFINED_MASK_RANGE_VERSION,
                PHOTO_BEVEL_RANGE_VERSION, DISPLACEMENT_RANGE_VERSION
            )) return true
        val layers = optJSONArray("layers") ?: return false
        return (0 until layers.length()).any { index -> layers.optJSONObject(index)?.has(EFFECT_STACK) == true }
    }

    private fun JSONObject.usesCubicWire(): Boolean {
        if (optInt("version", -1) in setOf(CUBIC_PATH_VERSION, CUBIC_GRADIENT_VERSION, CUBIC_DIFFERENCE_VERSION,
                CUBIC_UNION_VERSION, CUBIC_OVERLAP_VERSION, CUBIC_BOOLEAN_GRADIENT_VERSION,
                CUBIC_BOOLEAN_DASH_VERSION, CUBIC_MULTI_CONTOUR_BOOLEAN_VERSION)) return true
        val layers = optJSONArray("layers") ?: return false
        return (0 until layers.length()).any { index -> layers.optJSONObject(index)?.has(ProCubicPathCodec.FIELD) == true }
    }

    private fun JSONObject.usesAuthoredRepairWire(): Boolean {
        if (optInt("version", -1) in setOf(
                AUTHORED_CLONE_VERSION, AUTHORED_HEAL_VERSION, HARMONIC_FILL_VERSION, SEAMLESS_BLEND_VERSION,
                ALIGNED_CLONE_VERSION, CLONE_STACK_SAMPLING_VERSION, HEAL_STACK_SAMPLING_VERSION
            )) return true
        val layers = optJSONArray("layers") ?: return false
        return (0 until layers.length()).any { index ->
            val layer = layers.optJSONObject(index)
            layer?.has(ProAuthoredCloneCodec.FIELD) == true || layer?.has(AUTHORED_HEAL) == true
        }
    }

    private fun JSONObject.usesPrecisionWire(): Boolean {
        if (optInt("version", -1) in setOf(ADVANCED_PRECISION_VERSION, VECTOR_PERSPECTIVE_VERSION,
                PHOTO_PERSPECTIVE_VERSION, MASKED_PHOTO_PERSPECTIVE_VERSION,
                HARD_CONTOUR_PHOTO_PERSPECTIVE_VERSION, CLIPPED_PHOTO_PERSPECTIVE_VERSION,
                FEATHERED_PHOTO_PERSPECTIVE_VERSION, MASKED_CLIPPED_PHOTO_PERSPECTIVE_VERSION,
                GROUP_MASK_PHOTO_PERSPECTIVE_VERSION, VERIFIED_P3_PNG_LAYER_VERSION,
                VERIFIED_SRGB_PNG_LAYER_VERSION, OWNED_AND_GROUP_MASK_PHOTO_PERSPECTIVE_VERSION,
                GROUP_FEATHERED_PHOTO_PERSPECTIVE_VERSION, MANAGED_PNG_LAYER_VERSION, TIFF_LAYER_VERSION)) return true
        val layers = optJSONArray("layers") ?: return false
        return (0 until layers.length()).any { index ->
            val layer = layers.optJSONObject(index)
            layer?.has(VERIFIED_P3_PNG_LAYER) == true || layer?.has(VERIFIED_SRGB_PNG_LAYER) == true ||
                layer?.has(MANAGED_PNG_LAYER) == true || layer?.has(TIFF_LAYER) == true ||
                layer?.has(ProLayerPrecisionCodec.FIELD) == true ||
                layer?.optJSONObject("mask")?.optJSONObject("imageAnchor")
                    ?.has(ProLayerPrecisionCodec.FIELD) == true
        }
    }

    private fun JSONObject.usesColorRangeWire(): Boolean {
        if (optInt("version", -1) in setOf(COLOR_RANGE_VERSION, COLOR_RANGE_SET_VERSION,
                COLOR_RANGE_REFINEMENT_VERSION, LARGE_COLOR_RANGE_VERSION,
                LARGE_COLOR_RANGE_REFINEMENT_VERSION)) return true
        val layers = optJSONArray("layers") ?: return false
        return (0 until layers.length()).any { index ->
            val mask = layers.optJSONObject(index)?.optJSONObject(PAINTED_MASK)
            mask?.has(ProColorRangeCodec.FIELD) == true || mask?.has(COLOR_RANGE_REFINEMENT) == true
        }
    }

    private fun JSONObject.usesMaskAttachmentWire(): Boolean {
        val version = optInt("version", -1)
        if (version == PAINTED_ATTACHMENT_VERSION || version == FROZEN_PAINTED_PERSPECTIVE_VERSION) return true
        val layers = optJSONArray("layers") ?: return false
        return (0 until layers.length()).any { index ->
            layers.optJSONObject(index)?.optJSONObject(PAINTED_MASK)?.has(ProPaintedMaskAttachmentCodec.FIELD) == true
        }
    }

    private fun JSONObject.usesPaintedStrokePressureWire(): Boolean {
        if (optInt("version", -1) == PAINTED_STROKE_PRESSURE_VERSION) return true
        val layers = optJSONArray("layers") ?: return false
        return (0 until layers.length()).any { index ->
            layers.optJSONObject(index)?.optJSONObject(PAINTED_MASK)?.optJSONArray("strokes")
                ?.let(ProMaskStrokeCodec::hasPressure) == true
        }
    }

    private fun JSONObject.usesMaskStrokeFlowWire(): Boolean {
        if (optInt("version", -1) in PAINTED_STROKE_FLOW_VERSION..GROUP_FILTER_STROKE_FLOW_VERSION) return true
        val layers = optJSONArray("layers") ?: return false
        return (0 until layers.length()).any { index ->
            layers.optJSONObject(index)?.optJSONObject(PAINTED_MASK)?.optJSONArray("strokes")
                ?.let(ProMaskStrokeCodec::hasFlow) == true
        }
    }

    private fun JSONObject.usesPaintedStrokeOpacityWire(): Boolean {
        if (optInt("version", -1) == PAINTED_STROKE_OPACITY_VERSION) return true
        val layers = optJSONArray("layers") ?: return false
        return (0 until layers.length()).any { index ->
            val strokes = layers.optJSONObject(index)?.optJSONObject(PAINTED_MASK)?.optJSONArray("strokes")
            strokes != null && ProMaskStrokeCodec.hasOpacity(strokes)
        }
    }

    private fun JSONObject.usesOriginalIdentityWire(): Boolean =
        optInt("version", -1) == ORIGINAL_IDENTITY_VERSION ||
            optJSONArray("layers")?.let { layers ->
                (0 until layers.length()).any { layers.optJSONObject(it)?.has(ORIGINAL_IDENTITY) == true }
            } == true

    private fun JSONObject.usesLocalToneWire(): Boolean {
        if (optInt("version", -1) in setOf(
                LOCAL_TONE_VERSION, LOCAL_SHARPEN_VERSION, LOCAL_BLUR_VERSION, LOCAL_GRAIN_VERSION
            )) return true
        val layers = optJSONArray("layers") ?: return false
        return (0 until layers.length()).any { index -> layers.optJSONObject(index)?.has(ProLocalToneCodec.FIELD) == true }
    }

    private fun JSONObject.usesLiquifyWire(): Boolean {
        if (optInt("version", -1) in setOf(
                LIQUIFY_VERSION, LIQUIFY_MODES_VERSION, MATERIAL_RETEXTURE_VERSION, LIQUIFY_PULL_VERSION,
                LIQUIFY_REGION_VERSION, MATERIAL_REGION_VERSION, LIQUIFY_MATERIAL_PHASE_VERSION
            )) return true
        val layers = optJSONArray("layers") ?: return false
        return (0 until layers.length()).any { index -> layers.optJSONObject(index)?.has(ProLiquifyCodec.FIELD) == true }
    }

    private fun JSONObject.usesBrushDynamicsWire(): Boolean {
        if (optInt("version", -1) in setOf(
                BRUSH_DYNAMICS_VERSION, BRUSH_TEXTURE_VERSION, BRUSH_STYLUS_TILT_VERSION, BRUSH_BRISTLES_VERSION
            )) return true
        val layers = optJSONArray("layers") ?: return false
        return (0 until layers.length()).any { index -> layers.optJSONObject(index)?.has(ProBrushDynamicsCodec.FIELD) == true }
    }

    private fun JSONObject.usesBackdropGradientWire(): Boolean {
        if (optInt("version", -1) == BACKDROP_GRADIENT_VERSION) return true
        val layers = optJSONArray("layers") ?: return false
        return (0 until layers.length()).any { index -> layers.optJSONObject(index)?.has(BACKDROP_GRADIENT) == true }
    }

    private fun JSONObject.usesImportedPixelMaskWire(): Boolean {
        if (optInt("version", -1) == IMPORTED_PIXEL_MASK_VERSION) return true
        val layers = optJSONArray("layers") ?: return false
        return (0 until layers.length()).any { index ->
            layers.optJSONObject(index)?.optJSONObject(PAINTED_MASK)?.has(ProImportedPixelMaskCodec.FIELD) == true
        }
    }

    private fun JSONObject.usesPhotoMaskDensityWire(): Boolean =
        optInt("version", -1) == PHOTO_MASK_DENSITY_VERSION ||
            optJSONArray("layers")?.let { layers ->
                (0 until layers.length()).any { index ->
                    layers.optJSONObject(index)?.optJSONObject(PAINTED_MASK)?.has("density") == true
                }
            } == true

    private fun JSONObject.usesPaintedLinkedSelectionWire(): Boolean =
        optInt("version", -1) == PAINTED_LINKED_SELECTION_VERSION ||
            optJSONArray("layers")?.let { layers ->
                (0 until layers.length()).any { index ->
                    layers.optJSONObject(index)?.optJSONObject(PAINTED_MASK)?.has(LINKED_SELECTION) == true
                }
            } == true

    private fun JSONObject.usesSelectionInversionWire(): Boolean {
        val version = optInt("version", -1)
        if (version in SELECTION_INVERSION_VERSION..REFINED_SELECTION_INVERSION_VERSION ||
            version in GROUPED_SAVED_SELECTION_VERSION..GROW_SHRINK_SELECTION_COVERAGE_VERSION) return true
        fun JSONObject?.hasInversion(): Boolean =
            this?.optJSONArray("operations")?.let(ProCompoundMaskCodec::hasInversion) == true
        val channels = optJSONObject(SAVED_SELECTIONS)?.optJSONArray("channels")
        if (channels != null && (0 until channels.length()).any { channels.optJSONObject(it).hasInversion() }) return true
        val layers = optJSONArray("layers") ?: return false
        return (0 until layers.length()).any { layers.optJSONObject(it)?.optJSONObject(COMPOUND_MASK).hasInversion() }
    }

    private fun JSONObject.usesSavedColorRangesWire(): Boolean =
        has(ProSavedColorRangesCodec.FIELD) || optInt("version", -1) == SAVED_COLOR_RANGES_VERSION

    private fun JSONObject.usesOraExternalTextWire(): Boolean =
        has(ORA_EXTERNAL_TEXT) || optInt("version", -1) == ORA_EXTERNAL_TEXT_VERSION

    private fun JSONObject.usesPsdCopyrightWire(): Boolean =
        has(PSD_COPYRIGHT) || optInt("version", -1) == PSD_COPYRIGHT_VERSION

    private fun JSONObject.usesStrictEnvelopeWire(): Boolean =
        usesOraExternalTextWire() || usesPsdCopyrightWire() ||
            optInt("version", -1) == DISPLACEMENT_RANGE_VERSION

    private fun readProjectObject(reader: JsonReader, allowLegacyTrailing: Boolean = false): JSONObject? {
        var repeatedName = false
        var psdCopyrightWireSeen = false
        val root = readProjectValue(reader, 0, onRepeatedName = { repeatedName = true },
            documentObject = true, onPsdCopyrightWire = { psdCopyrightWireSeen = true }) as? JSONObject ?: return null
        fun JSONObject.requiresStrictWire() = usesLayerHierarchy() || usesSubjectWire() || usesEffectWire() ||
            usesSizedCanvasWire() || usesAuthoredRefinementWire() || usesCubicWire() || usesAuthoredRepairWire() ||
            usesPrecisionWire() || usesColorRangeWire() || usesLiquifyWire() || usesLocalToneWire() || usesMaskAttachmentWire() || usesBrushDynamicsWire() ||
            usesBackdropGradientWire() || usesImportedPixelMaskWire() || usesPaintedStrokeOpacityWire() ||
            usesOriginalIdentityWire() || usesSavedColorRangesWire() || usesPaintedStrokePressureWire() ||
            usesMaskStrokeFlowWire() || usesSelectionInversionWire() || usesPaintedLinkedSelectionWire() ||
            usesPhotoMaskDensityWire() || usesOraExternalTextWire() || usesPsdCopyrightWire() ||
            optInt("version", -1) in COMPOUND_MASK_VERSION..GROUP_MASK_VERSION
        // A later duplicate must not hide a new copyright field or version stamp.
        val strict = psdCopyrightWireSeen || root.requiresStrictWire() ||
            root.optJSONObject(RESET_DOCUMENT)?.requiresStrictWire() == true
        if (strict && repeatedName) return null
        if ((strict || !allowLegacyTrailing) && reader.peek() != JsonToken.END_DOCUMENT) return null
        return root
    }

    private fun readProjectValue(
        reader: JsonReader, depth: Int, onRepeatedName: () -> Unit,
        documentObject: Boolean, onPsdCopyrightWire: () -> Unit
    ): Any {
        // Our layer/mask/reset schema is shallow; malformed input must not recurse
        // indefinitely before the existing document validator gets to inspect it.
        require(depth <= 32) { "Project JSON nesting is too deep" }
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JSONObject().apply {
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    if (has(name)) onRepeatedName()
                    put(name, readProjectValue(reader, depth + 1, onRepeatedName,
                        documentObject = depth == 0 && name == RESET_DOCUMENT,
                        onPsdCopyrightWire = onPsdCopyrightWire))
                    if (documentObject && (name == PSD_COPYRIGHT || name == "version") &&
                        usesPsdCopyrightWire()) onPsdCopyrightWire()
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JSONArray().apply {
                reader.beginArray()
                while (reader.hasNext()) put(readProjectValue(reader, depth + 1, onRepeatedName,
                    documentObject = false, onPsdCopyrightWire = onPsdCopyrightWire))
                reader.endArray()
            }
            JsonToken.STRING -> reader.nextString()
            JsonToken.NUMBER -> reader.nextString().let { it.toLongOrNull() ?: it.toDouble() }
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
            else -> throw IllegalArgumentException("Expected project JSON value")
        }
    }

    @Synchronized fun delete(context: Context, name: String): Boolean {
        val target = projectPath(context, name) ?: return false
        val file = target.base
        try { NamedProjectIdentity.recoverPublication(file, projectReadLimit()) }
        catch (_: Exception) { return false }
        val projectFiles = listOf(file, target.backup, File(file.path + ".new"))
        if (projectFiles.none { it.exists() }) return false
        AtomicFile(file).delete()
        val deleted = projectFiles.none { it.exists() }
        if (deleted) NamedProjectIdentity.forget(context, ProjectKind.PRO, target.name)
        return deleted
    }
}
