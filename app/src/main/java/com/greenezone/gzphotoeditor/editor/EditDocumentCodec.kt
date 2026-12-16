package com.greenezone.gzphotoeditor.editor

import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.UUID

/**
 * Versioned, deterministic, bounded pure-Kotlin project format.
 * No external files, source photos, network identifiers or executable data.
 */
object EditDocumentCodec {
    private const val LEGACY_VERSION = "1"
    private const val ANCHORED_PRIVACY_VERSION = "2"
    private const val PRECISION_LENS_VERSION = "3"
    private const val PRECISION_LENS_KEY = "precision.lens"
    private const val PRECISION_DETAIL_VERSION = "4"
    private const val PRECISION_DETAIL_KEY = "precision.detail"
    private const val PRECISION_PROFILE_VERSION = "5"
    private const val PRECISION_PROFILE_KEY = "precision.profile"
    private const val TEXT_ARC_VERSION = "6"
    private const val STICKER_VERSION = "7"
    private const val TEXT_PARAGRAPH_VERSION = "8"
    private const val FRAME_VERSION = "9"
    private const val PRECISION_PERSPECTIVE_VERSION = "10"
    private const val PRECISION_HORIZONTAL_VERSION = "11"
    private const val JUSTIFIED_TEXT_VERSION = "12"
    private const val CALIBRATED_LENS_VERSION = "13"
    private const val BUNDLED_TEXT_FONT_VERSION = "14"
    private const val TEXT_BACKDROP_VERSION = "15"
    private const val PRECISION_STRAIGHTEN_VERSION = "16"
    private const val PRECISION_WHITE_BALANCE_VERSION = "17"
    private const val PRECISION_WHITE_BALANCE_KEY = "precision.whiteBalance"
    private const val PRECISION_TONE_VERSION = "18"
    private const val PRECISION_TONE_KEY = "precision.tone"
    private const val PRECISION_CURVE_VERSION = "19"
    private const val PRECISION_CURVE_KEY = "precision.masterCurve"
    private const val PRECISION_SATURATION_VERSION = "20"
    private const val PRECISION_SATURATION_KEY = "precision.saturation"
    private const val PRECISION_COMPONENT_CURVE_VERSION = "21"
    private const val PRECISION_COMPONENT_CURVE_KEY = "precision.componentCurves"
    private const val PRECISION_COLOR_MIXER_VERSION = "22"
    private const val PRECISION_COLOR_MIXER_KEY = "precision.colorMixer"
    private const val TEXT_VERTICAL_ALIGNMENT_VERSION = "23"
    private const val ORDINARY_UPRIGHT_VERSION = "24"
    private const val HORIZONTAL_UPRIGHT_VERSION = "25"
    private const val EDGE_LIGHTENING_VERSION = "26"
    private const val FRAME_SHAPE_ORDER_VERSION = "27"
    private const val FRAME_SHAPE_INK_ORDER_VERSION = "28"
    private const val FRAME_SHAPE_ORDER_KEY = "creative.frameShapeOrder"
    private const val FRAME_SHAPE_LAYOUT_KEY = "creative.frameShapeOrder.layout"
    private const val EDGE_LIGHTENING_LAYOUT_KEY = "edgeLightening.layout"
    private const val EDGE_LIGHTENING_KEY = "edgeLightening.amount"
    private const val ORDINARY_UPRIGHT_LAYOUT_KEY = "upright.layout"
    private const val UPRIGHT_KEY = "upright.vertical"
    private const val HORIZONTAL_UPRIGHT_KEY = "upright.horizontal"
    private val ordinaryUprightLayouts = setOf(
        LEGACY_VERSION, ANCHORED_PRIVACY_VERSION, TEXT_ARC_VERSION, STICKER_VERSION,
        TEXT_PARAGRAPH_VERSION, FRAME_VERSION, JUSTIFIED_TEXT_VERSION, BUNDLED_TEXT_FONT_VERSION,
        TEXT_BACKDROP_VERSION, TEXT_VERTICAL_ALIGNMENT_VERSION
    )
    private val edgeLighteningLayouts = ordinaryUprightLayouts + setOf(ORDINARY_UPRIGHT_VERSION, HORIZONTAL_UPRIGHT_VERSION)
    private const val CALIBRATED_LENS_KEY = "precision.lensCalibration"
    private const val CALIBRATED_VIGNETTE_KEY = "precision.calibratedVignette"
    private const val CALIBRATED_FRINGE_KEY = "precision.calibratedFringe"
    private const val CALIBRATED_DISTORTION_KEY = "precision.calibratedDistortion"
    private const val PRECISION_PERSPECTIVE_KEY = "precision.perspective"
    private const val FRAME_KEY = "creative.frame"
    private const val STICKER_PREFIX = "creative.sticker."
    private const val STICKER_COUNT = "creative.sticker.count"
    private const val TEXT_PREFIX = "creative.text."
    private const val TEXT_ARC_SUFFIX = ".arc"
    private const val TEXT_PARAGRAPH_SUFFIX = ".paragraph"
    private const val TEXT_FONT_SUFFIX = ".font"
    private const val TEXT_BACKDROP_SUFFIX = ".backdrop"
    private const val MAX_STROKES = 40
    private const val MAX_BRUSH_POINTS = 640
    private const val MAX_INK_POINTS = 500
    private const val MAX_INK_DECIMAL_CHARS = 18
    private const val MAX_EXACT_DOUBLE_INTEGER = 9_007_199_254_740_992L
    // In 10^22 = 2^22 * 5^22, the odd factor fits a double significand.
    private val inkDecimalDivisors = doubleArrayOf(
        1e0, 1e1, 1e2, 1e3, 1e4, 1e5, 1e6, 1e7, 1e8, 1e9, 1e10, 1e11,
        1e12, 1e13, 1e14, 1e15, 1e16, 1e17, 1e18, 1e19, 1e20, 1e21, 1e22
    )
    internal const val MAX_ENCODED_CHARS = 2_000_000

    internal class RecipeTooLarge : IllegalArgumentException("Edit recipe is too large")

    private class RecipeFields(private val limit: Int) {
        private val values = sortedMapOf<String, String>()
        private var lengthWithTrailingNewline = 0L

        operator fun set(key: String, value: String) {
            val previous = values.put(key, value)
            lengthWithTrailingNewline += if (previous == null) {
                key.length.toLong() + value.length + 2
            } else {
                (value.length - previous.length).toLong()
            }
            if (lengthWithTrailingNewline - 1 > limit) throw RecipeTooLarge()
        }

        fun encode(): String {
            // Keys, enums, numbers and flags are ASCII. Free text is encoded in Base64.
            // Allocate the exact byte count instead of growing a large UTF-16 buffer.
            val bytes = ByteArray((lengthWithTrailingNewline - 1).toInt())
            var offset = 0
            for ((key, value) in values) {
                if (offset != 0) bytes[offset++] = '\n'.code.toByte()
                for (char in key) bytes[offset++] = char.code.toByte()
                bytes[offset++] = '='.code.toByte()
                for (char in value) bytes[offset++] = char.code.toByte()
            }
            return String(bytes, StandardCharsets.US_ASCII)
        }
    }

    fun encode(document: EditDocument): String = encodeBounded(document, Int.MAX_VALUE)

    internal fun encodeBounded(document: EditDocument, maxChars: Int = MAX_ENCODED_CHARS): String {
        // Never report a successful save of only a prefix of the active drawing.
        // UI transactions enforce this too; persistence is the final boundary.
        if (document.creative.strokes.size > CreativeRaster.MAX_INK) throw RecipeTooLarge()
        val fields = RecipeFields(maxChars)
        val privacy = document.privacy.take(PrivacyRaster.MAX_EDITS)
        val stickers = document.creative.stickers
        require(stickers.size <= StickerOverlay.LIMIT && stickers.map(StickerOverlay::id).distinct().size == stickers.size)
        val styledText = document.creative.text.filter {
            it.arc != null || it.paragraph != null || it.backdrop != null ||
                it.font.bundled
        }
        val hasBackdrop = styledText.any { it.backdrop != null }
        val hasBundledFont = styledText.any { it.font.bundled }
        val hasParagraph = styledText.any { it.paragraph != null }
        val hasJustifiedText = styledText.any { it.paragraph?.justified == true }
        val hasVerticalAlignment = styledText.any {
            val alignment = it.paragraph?.verticalAlignment
            alignment != null && alignment != TextVerticalAlignment.CENTER
        }
        val photoFrame = document.creative.frame
        val lensCalibration = document.precisionLens.calibrationProfile
        val straightened = document.precisionPerspective.straighten != 0f
        val whiteBalanced = !document.precisionWhiteBalance.isNeutral
        val toneEdited = !document.precisionTone.isNeutral
        val curveEdited = !document.precisionCurve.isNeutral
        val saturationEdited = !document.precisionSaturation.isNeutral
        val componentCurvesEdited = !document.precisionComponentCurves.isNeutral
        val colorMixed = !document.precisionColorMixer.isNeutral
        val layout = when {
            photoFrame != null || stickers.isNotEmpty() || styledText.isNotEmpty() -> {
                require(document.precisionProfile.isNeutral && document.precisionDetail.isNeutral &&
                    document.precisionLens.isNeutral && document.precisionPerspective.isNeutral &&
                    document.precisionWhiteBalance.isNeutral && document.precisionTone.isNeutral &&
                    document.precisionCurve.isNeutral && document.precisionSaturation.isNeutral &&
                    document.precisionComponentCurves.isNeutral && document.precisionColorMixer.isNeutral &&
                    styledText.all { it.content.take(500).isNotBlank() } &&
                    document.creative.text.drop(CreativeRaster.MAX_TEXT).none {
                        it.arc != null || it.paragraph != null || it.backdrop != null ||
                            it.font.bundled
                    }) { "Invalid creative layer recipe." }
                when {
                    hasVerticalAlignment -> TEXT_VERTICAL_ALIGNMENT_VERSION
                    hasBackdrop -> TEXT_BACKDROP_VERSION
                    hasBundledFont -> BUNDLED_TEXT_FONT_VERSION
                    hasJustifiedText -> JUSTIFIED_TEXT_VERSION
                    photoFrame != null -> FRAME_VERSION
                    hasParagraph -> TEXT_PARAGRAPH_VERSION
                    stickers.isNotEmpty() -> STICKER_VERSION
                    else -> TEXT_ARC_VERSION
                }
            }
            lensCalibration != null || straightened || whiteBalanced || toneEdited ||
                curveEdited || saturationEdited || componentCurvesEdited || colorMixed -> {
                require(document.supportsPrecisionRecipe()) {
                    when {
                        colorMixed -> "Color mixer requires a high-bit recipe."
                        componentCurvesEdited -> "RGB component curves require a high-bit recipe."
                        saturationEdited -> "Saturation requires a high-bit recipe."
                        curveEdited -> "The master curve requires a high-bit recipe."
                        toneEdited -> "Contrast, highlights and shadows require a high-bit recipe."
                        whiteBalanced -> "White balance requires a high-bit recipe."
                        straightened -> "Straighten requires a high-bit recipe."
                        else -> "A lens calibration requires a high-bit recipe."
                    }
                }
                lensCalibration?.let { fields[CALIBRATED_LENS_KEY] = it.wire() }
                if (document.precisionLens.useVignetteWithCalibration) fields[CALIBRATED_VIGNETTE_KEY] = "1"
                if (document.precisionLens.useFringeWithCalibration) fields[CALIBRATED_FRINGE_KEY] = "1"
                if (document.precisionLens.useDistortionWithCalibration) fields[CALIBRATED_DISTORTION_KEY] = "1"
                if (!document.precisionLens.isManualNeutral) fields[PRECISION_LENS_KEY] = document.precisionLens.wire()
                if (!document.precisionDetail.isNeutral) fields[PRECISION_DETAIL_KEY] = document.precisionDetail.wire()
                if (!document.precisionProfile.isNeutral) fields[PRECISION_PROFILE_KEY] = document.precisionProfile.wire()
                if (!document.precisionPerspective.isNeutral) fields[PRECISION_PERSPECTIVE_KEY] = document.precisionPerspective.wire()
                if (whiteBalanced) fields[PRECISION_WHITE_BALANCE_KEY] = document.precisionWhiteBalance.wire()
                if (toneEdited) fields[PRECISION_TONE_KEY] = document.precisionTone.wire()
                if (curveEdited) fields[PRECISION_CURVE_KEY] = document.precisionCurve.wire()
                if (saturationEdited) fields[PRECISION_SATURATION_KEY] = document.precisionSaturation.wire()
                if (componentCurvesEdited) fields[PRECISION_COMPONENT_CURVE_KEY] = document.precisionComponentCurves.wire()
                if (colorMixed) fields[PRECISION_COLOR_MIXER_KEY] = document.precisionColorMixer.wire()
                when {
                    colorMixed -> PRECISION_COLOR_MIXER_VERSION
                    componentCurvesEdited -> PRECISION_COMPONENT_CURVE_VERSION
                    saturationEdited -> PRECISION_SATURATION_VERSION
                    curveEdited -> PRECISION_CURVE_VERSION
                    toneEdited -> PRECISION_TONE_VERSION
                    whiteBalanced -> PRECISION_WHITE_BALANCE_VERSION
                    straightened -> PRECISION_STRAIGHTEN_VERSION
                    else -> CALIBRATED_LENS_VERSION
                }
            }
            !document.precisionPerspective.isNeutral -> {
                require(document.supportsPrecisionRecipe()) { "Perspective correction requires a high-bit recipe." }
                fields[PRECISION_PERSPECTIVE_KEY] = document.precisionPerspective.wire()
                if (!document.precisionProfile.isNeutral) fields[PRECISION_PROFILE_KEY] = document.precisionProfile.wire()
                if (!document.precisionDetail.isNeutral) fields[PRECISION_DETAIL_KEY] = document.precisionDetail.wire()
                if (!document.precisionLens.isNeutral) fields[PRECISION_LENS_KEY] = document.precisionLens.wire()
                if (document.precisionPerspective.horizontal == 0f) PRECISION_PERSPECTIVE_VERSION
                else PRECISION_HORIZONTAL_VERSION
            }
            !document.precisionProfile.isNeutral -> {
                require(document.supportsPrecisionRecipe()) { "Working-profile edits require a high-bit recipe." }
                fields[PRECISION_PROFILE_KEY] = document.precisionProfile.wire()
                if (!document.precisionDetail.isNeutral) fields[PRECISION_DETAIL_KEY] = document.precisionDetail.wire()
                if (!document.precisionLens.isNeutral) fields[PRECISION_LENS_KEY] = document.precisionLens.wire()
                PRECISION_PROFILE_VERSION
            }
            !document.precisionDetail.isNeutral -> {
                require(document.supportsPrecisionRecipe()) { "Detail adjustments require a high-bit recipe." }
                fields[PRECISION_DETAIL_KEY] = document.precisionDetail.wire()
                if (!document.precisionLens.isNeutral) fields[PRECISION_LENS_KEY] = document.precisionLens.wire()
                PRECISION_DETAIL_VERSION
            }
            !document.precisionLens.isNeutral -> {
                require(document.supportsPrecisionRecipe()) { "Optical corrections require a high-bit recipe." }
                fields[PRECISION_LENS_KEY] = document.precisionLens.wire()
                PRECISION_LENS_VERSION
            }
            privacy.any { it.authoringGeometry != null } -> ANCHORED_PRIVACY_VERSION
            else -> LEGACY_VERSION
        }
        val hasHorizontal = document.horizontalUpright != 0f || privacy.any {
            (it.authoringGeometry?.horizontalUpright ?: 0f) != 0f
        }
        val hasUpright = hasHorizontal || document.verticalUpright != 0f || privacy.any {
            (it.authoringGeometry?.verticalUpright ?: 0f) != 0f
        }
        val recipeVersion = when {
            hasHorizontal -> HORIZONTAL_UPRIGHT_VERSION
            hasUpright -> ORDINARY_UPRIGHT_VERSION
            else -> layout
        }
        if (document.edgeLightening != 0f) {
            require(recipeVersion in edgeLighteningLayouts) { "Edge lightening requires an ordinary photo recipe." }
            fields["version"] = EDGE_LIGHTENING_VERSION
            fields[EDGE_LIGHTENING_LAYOUT_KEY] = recipeVersion
            fields[EDGE_LIGHTENING_KEY] = document.edgeLightening.toString()
        } else {
            fields["version"] = recipeVersion
        }
        document.creative.frameShapeOrder?.let { order ->
            val baseVersion = if (document.edgeLightening != 0f) EDGE_LIGHTENING_VERSION else recipeVersion
            require(baseVersion in edgeLighteningLayouts || baseVersion == EDGE_LIGHTENING_VERSION)
            val orderedInk = order.any { it.kind == FrameShapeKind.INK }
            val maxOrder = CreativeRaster.MAX_SHAPES + 1 + if (orderedInk) CreativeRaster.MAX_INK else 0
            require(order.size <= maxOrder)
            if (orderedInk) {
                require(document.creative.shapes.size <= CreativeRaster.MAX_SHAPES)
                require(document.creative.strokes.all { stroke ->
                    !stroke.erase && stroke.points.isNotEmpty() && stroke.points.size <= MAX_INK_POINTS &&
                        stroke.points.all { it.x.isFinite() && it.y.isFinite() && it.x in 0f..1f && it.y in 0f..1f } &&
                        stroke.thickness in .0015f..0.16f && stroke.opacity in 0f..1f
                }) { "Invalid ordered ink recipe." }
            }
            fields["version"] = if (orderedInk) FRAME_SHAPE_INK_ORDER_VERSION else FRAME_SHAPE_ORDER_VERSION
            fields[FRAME_SHAPE_LAYOUT_KEY] = baseVersion
            fields[FRAME_SHAPE_ORDER_KEY] = order.joinToString(",") {
                val prefix = when (it.kind) {
                    FrameShapeKind.FRAME -> "F"
                    FrameShapeKind.SHAPE -> "S"
                    FrameShapeKind.INK -> "I"
                }
                "$prefix:${it.id}"
            }
        }
        if (hasUpright) {
            require(layout in ordinaryUprightLayouts) { "Ordinary Upright needs an ordinary photo recipe." }
            fields[ORDINARY_UPRIGHT_LAYOUT_KEY] = layout
            if (document.verticalUpright != 0f) {
                require(document.verticalUpright in -1f..1f) { "Invalid ordinary Upright value." }
                fields[UPRIGHT_KEY] = document.verticalUpright.toString()
            }
            if (document.horizontalUpright != 0f) {
                require(document.horizontalUpright in -1f..1f) { "Invalid ordinary Horizontal Upright value." }
                fields[HORIZONTAL_UPRIGHT_KEY] = document.horizontalUpright.toString()
            }
        }
        ControlCatalog.all.forEach { control ->
            fields["control." + control.name] = control.read(document.grade).toString()
        }
        for (channel in CurveChannel.entries) {
            fields["curve." + channel.name] = CurveMath.get(document.grade, channel).values.joinToString(",")
        }
        fields["rotation"] = document.quarterTurns.toString()
        fields["horizontalFlip"] = document.mirrored.toString()
        fields["verticalFlip"] = document.flipVertical.toString()
        fields["cropRatio"] = document.crop.name
        fields["cropX"] = document.cropCenterX.toString()
        fields["cropY"] = document.cropCenterY.toString()
        fields["straighten"] = document.straightenDegrees.toString()
        val masks = document.masks.take(4)
        fields["mask.count"] = masks.size.toString()
        for ((index, mask) in masks.withIndex()) {
            val prefix = "mask.$index."
            fields[prefix + "kind"] = mask.kind.name
            fields[prefix + "x"] = mask.centerX.toString()
            fields[prefix + "y"] = mask.centerY.toString()
            fields[prefix + "radius"] = mask.radius.toString()
            fields[prefix + "feather"] = mask.feather.toString()
            fields[prefix + "exposure"] = mask.exposure.toString()
            fields[prefix + "contrast"] = mask.contrast.toString()
            fields[prefix + "saturation"] = mask.saturation.toString()
            val strokes = mask.strokes.take(MAX_STROKES)
            fields[prefix + "stroke.count"] = strokes.size.toString()
            strokes.forEachIndexed { strokeIndex, stroke ->
                fields[prefix + "stroke.$strokeIndex"] =
                    stroke.points.take(MAX_BRUSH_POINTS).joinToString(";") { "${it.x},${it.y}" }
            }
        }
        fields["privacy.count"] = privacy.size.toString()
        for ((index, mark) in privacy.withIndex()) {
            val prefix = "privacy.$index."
            fields[prefix + "kind"] = mark.kind.name
            fields[prefix + "x"] = mark.centerX.toString()
            fields[prefix + "y"] = mark.centerY.toString()
            fields[prefix + "width"] = mark.width.toString()
            fields[prefix + "height"] = mark.height.toString()
            fields[prefix + "strength"] = mark.strength.toString()
            fields[prefix + "feather"] = mark.feather.toString()
            fields[prefix + "brushSize"] = mark.brushSize.toString()
            fields[prefix + "color"] = mark.color.toString()
            mark.authoringGeometry?.let { geometry ->
                val anchor = prefix + "geometry."
                fields[anchor + "rotation"] = geometry.quarterTurns.toString()
                fields[anchor + "horizontalFlip"] = geometry.mirrored.toString()
                fields[anchor + "verticalFlip"] = geometry.flipVertical.toString()
                fields[anchor + "cropRatio"] = geometry.crop.name
                fields[anchor + "cropX"] = geometry.cropCenterX.toString()
                fields[anchor + "cropY"] = geometry.cropCenterY.toString()
                fields[anchor + "straighten"] = geometry.straightenDegrees.toString()
                if (geometry.verticalUpright != 0f) {
                    require(geometry.verticalUpright in -1f..1f) { "Invalid authored Upright value." }
                    fields[anchor + UPRIGHT_KEY] = geometry.verticalUpright.toString()
                }
                if (geometry.horizontalUpright != 0f) {
                    require(geometry.horizontalUpright in -1f..1f) { "Invalid authored Horizontal Upright value." }
                    fields[anchor + HORIZONTAL_UPRIGHT_KEY] = geometry.horizontalUpright.toString()
                }
                geometry.cropFrame?.let { frame ->
                    fields[anchor + "frame"] = listOf(frame.left, frame.top, frame.right, frame.bottom)
                        .joinToString(",")
                    if (geometry.cropFrameRatioLocked) fields[anchor + "frame.locked"] = "true"
                }
            }
            val strokes = mark.strokes.take(MAX_STROKES)
            fields[prefix + "stroke.count"] = strokes.size.toString()
            strokes.forEachIndexed { i, stroke ->
                fields[prefix + "stroke.$i"] =
                    stroke.points.take(MAX_BRUSH_POINTS).joinToString(";") { "${it.x},${it.y}" }
            }
        }
        document.cropFrame?.let { f ->
            fields["crop.frame"] = listOf(f.left, f.top, f.right, f.bottom).joinToString(",")
            if (document.cropFrameRatioLocked) fields["crop.frame.locked"] = "true"
        }
        val creative = document.creative
        fields["creative.text.count"] = creative.text.take(CreativeRaster.MAX_TEXT).size.toString()
        creative.text.take(CreativeRaster.MAX_TEXT).forEachIndexed { i, layer ->
            val pre = "creative.text." + i + "."
            fields[pre + "content"] = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(layer.content.take(500).toByteArray(StandardCharsets.UTF_8))
            fields[pre + "font"] = layer.font.name
            fields[pre + "align"] = layer.align.name
            fields[pre + "x"] = layer.x.toString(); fields[pre + "y"] = layer.y.toString()
            fields[pre + "w"] = layer.width.toString(); fields[pre + "h"] = layer.height.toString()
            fields[pre + "rotation"] = layer.rotation.toString()
            fields[pre + "size"] = layer.size.toString()
            fields[pre + "color"] = layer.color.toString()
            fields[pre + "opacity"] = layer.opacity.toString()
            fields[pre + "bold"] = layer.bold.toString()
            fields[pre + "italic"] = layer.italic.toString()
            fields[pre + "outline"] = layer.outline.toString()
            fields[pre + "outlineColor"] = layer.outlineColor.toString()
            fields[pre + "shadow"] = layer.shadow.toString()
            fields[pre + "spacing"] = layer.letterSpacing.toString()
            layer.arc?.let { fields[pre + "arc"] = it.wire() }
            layer.paragraph?.let { fields[pre + "paragraph"] = it.wire() }
            layer.backdrop?.let { fields[pre + "backdrop"] = it.wire() }
        }
        photoFrame?.let { fields[FRAME_KEY] = it.wire() }
        if (stickers.isNotEmpty()) {
            fields[STICKER_COUNT] = stickers.size.toString()
            stickers.forEachIndexed { index, sticker -> fields[STICKER_PREFIX + index] = sticker.wire() }
        }
        fields["creative.shape.count"] = creative.shapes.take(CreativeRaster.MAX_SHAPES).size.toString()
        creative.shapes.take(CreativeRaster.MAX_SHAPES).forEachIndexed { i, shape ->
            val pre = "creative.shape." + i + "."
            fields[pre + "kind"] = shape.kind.name
            fields[pre + "x"] = shape.x.toString(); fields[pre + "y"] = shape.y.toString()
            fields[pre + "w"] = shape.width.toString(); fields[pre + "h"] = shape.height.toString()
            fields[pre + "rotation"] = shape.rotation.toString()
            fields[pre + "color"] = shape.color.toString()
            fields[pre + "opacity"] = shape.opacity.toString()
            fields[pre + "thickness"] = shape.thickness.toString()
            fields[pre + "filled"] = shape.filled.toString()
        }
        fields["creative.ink.count"] = creative.strokes.take(CreativeRaster.MAX_INK).size.toString()
        creative.strokes.take(CreativeRaster.MAX_INK).forEachIndexed { i, stroke ->
            val pre = "creative.ink." + i + "."
            fields[pre + "color"] = stroke.color.toString()
            fields[pre + "opacity"] = stroke.opacity.toString()
            fields[pre + "width"] = stroke.thickness.toString()
            fields[pre + "erase"] = stroke.erase.toString()
            fields[pre + "points"] = stroke.points.take(MAX_INK_POINTS).joinToString(";") {
                it.x.toString() + "," + it.y.toString()
            }
        }
        return fields.encode()
    }

    fun decode(content: String): EditDocument? = decode(content, 0, MAX_ENCODED_CHARS)

    internal fun decodeSelectedRecipe(record: String, recipeStart: Int): EditDocument? =
        decode(record, recipeStart, MAX_ENCODED_CHARS)

    // Older Pro files could contain a larger recipe within their bounded project envelope.
    internal fun recoverProRecipe(content: String, projectLimit: Int): EditDocument? =
        decode(content, 0, projectLimit)

    private fun decodeInkPoints(value: String, range: IntRange): List<BrushPoint> {
        val points = ArrayList<BrushPoint>()
        var lastSeparator = range.last
        while (lastSeparator >= range.first && value[lastSeparator] != ';') lastSeparator--
        var start = range.first
        var tokens = 0
        while (start <= range.last && tokens < MAX_INK_POINTS) {
            // Only search with indexOf when a separator is known to be inside this field.
            val end = if (start <= lastSeparator) value.indexOf(';', start) else range.last + 1
            decodeInkPoint(value, start, end)?.let { points.add(it) }
            start = end + 1
            tokens++
        }
        return points
    }

    private fun decodeInkPoint(value: String, start: Int, end: Int): BrushPoint? {
        var comma = -1
        for (index in start until end) {
            if (value[index] == ',') {
                if (comma != -1) return null
                comma = index
            }
        }
        if (comma <= start || comma == end - 1) return null
        val x = inkCoordinate(value, start, comma)
        val y = inkCoordinate(value, comma + 1, end)
        return if (x.isFinite() && y.isFinite() && x in 0f..1f && y in 0f..1f) BrushPoint(x, y) else null
    }

    private fun inkCoordinate(value: String, start: Int, end: Int): Float {
        val digits = end - start - 2
        if (digits in 1..9 && value[start] == '0' && value[start + 1] == '.') {
            var numerator = 0
            for (index in start + 2 until end) {
                val digit = value[index] - '0'
                if (digit !in 0..9) return extendedInkCoordinate(value, start, end)
                numerator = numerator * 10 + digit
            }
            // With at most nine decimal places, any nonzero gap to a float
            // midpoint exceeds half a double ULP there (5^9 < 2^29).
            return (numerator / inkDecimalDivisors[digits]).toFloat()
        }
        return extendedInkCoordinate(value, start, end)
    }

    private fun extendedInkCoordinate(value: String, start: Int, end: Int): Float {
        val coordinate = boundedInkDecimal(value, start, end)
        if (!coordinate.isNaN()) return coordinate
        return value.substring(start, end).toFloatOrNull() ?: Float.NaN
    }

    private fun boundedInkDecimal(value: String, start: Int, end: Int): Float {
        // Eighteen characters bound the coefficient accumulation to fewer than 10^18.
        if (end - start > MAX_INK_DECIMAL_CHARS) return Float.NaN
        var index = start
        val negative = value[index] == '-'
        if (negative || value[index] == '+') index++
        var coefficient = 0L
        var digits = 0
        var decimalPoint = -1
        while (index < end) {
            val char = value[index]
            val digit = char - '0'
            if (digit in 0..9) {
                coefficient = coefficient * 10 + digit
                digits++
            } else if (char == '.' && decimalPoint == -1) {
                decimalPoint = index
            } else break
            index++
        }
        if (digits == 0 || coefficient > MAX_EXACT_DOUBLE_INTEGER) return Float.NaN
        var scale = if (decimalPoint == -1) 0 else index - decimalPoint - 1
        if (index < end) {
            if (value[index] != 'e' && value[index] != 'E') return Float.NaN
            index++
            if (index == end) return Float.NaN
            val negativeExponent = value[index] == '-'
            if (negativeExponent || value[index] == '+') index++
            if (end - index !in 1..2) return Float.NaN
            var exponent = 0
            while (index < end) {
                val digit = value[index++] - '0'
                if (digit !in 0..9) return Float.NaN
                exponent = exponent * 10 + digit
            }
            scale += if (negativeExponent) exponent else -exponent
        }
        if (scale !in inkDecimalDivisors.indices) return Float.NaN

        // The operands are exact doubles, and nonzero quotients stay in the
        // normal float range. A rounded double can only obscure direct float
        // rounding if it lands on a float midpoint. The 29 extra significand
        // bits identify that case, which goes through the direct parser.
        val magnitude = coefficient / inkDecimalDivisors[scale]
        if ((magnitude.toRawBits() and 0x1fffffffL) == 0x10000000L) return Float.NaN
        val rounded = magnitude.toFloat()
        return if (negative) -rounded else rounded
    }

    private inline fun recipeLines(
        source: String,
        recipeStart: Int,
        limit: Int,
        visit: (start: Int, end: Int) -> Unit
    ) {
        var start = recipeStart
        var cr = source.indexOf('\r', start).let { if (it < 0) source.length else it }
        var lf = source.indexOf('\n', start).let { if (it < 0) source.length else it }
        for (line in 0 until limit) {
            val end = minOf(cr, lf)
            visit(start, end)
            if (end == source.length) return
            start = if (end == cr && lf < source.length && lf == end + 1) end + 2 else end + 1
            if (cr < start) cr = source.indexOf('\r', start).let { if (it < 0) source.length else it }
            if (lf < start) lf = source.indexOf('\n', start).let { if (it < 0) source.length else it }
        }
    }

    private fun recipeKeyEnd(source: String, start: Int, end: Int): Int {
        var current = start
        while (current < end && source[current] != '=') current++
        return current
    }

    private fun decode(content: String, recipeStart: Int, limit: Int): EditDocument? {
        if (recipeStart !in 0..content.length || content.length - recipeStart > limit) return null
        val fields = LinkedHashMap<String, String>()
        // The large ink values can borrow the selected record until the owned points are decoded.
        val pointRanges = HashMap<String, IntRange>()
        recipeLines(content, recipeStart, 6000) { start, end ->
            val separator = recipeKeyEnd(content, start, end)
            if (separator > start && separator < end) {
                val key = content.substring(start, separator)
                if (key.startsWith("creative.ink.") && key.endsWith(".points")) {
                    pointRanges[key] = (separator + 1) until end
                } else {
                    fields[key] = content.substring(separator + 1, end)
                }
            }
        }
        fun countKeys(keys: Set<String>): Int {
            var count = 0
            recipeLines(content, recipeStart, Int.MAX_VALUE) { start, end ->
                if (content.substring(start, recipeKeyEnd(content, start, end)) in keys) count++
            }
            return count
        }

        val orderedInk = fields["version"] == FRAME_SHAPE_INK_ORDER_VERSION
        val orderedCreative = orderedInk || fields["version"] == FRAME_SHAPE_ORDER_VERSION
        val storedVersion = if (orderedCreative) {
            fields[FRAME_SHAPE_LAYOUT_KEY]?.takeIf { it in edgeLighteningLayouts || it == EDGE_LIGHTENING_VERSION }
                ?: return null
        } else {
            if (fields.keys.any { it.startsWith(FRAME_SHAPE_ORDER_KEY) }) return null
            fields["version"]
        }
        val edgeLighteningVersion = storedVersion == EDGE_LIGHTENING_VERSION
        val recipeVersion = if (edgeLighteningVersion) {
            fields[EDGE_LIGHTENING_LAYOUT_KEY]?.takeIf { it in edgeLighteningLayouts } ?: return null
        } else {
            if (EDGE_LIGHTENING_KEY in fields || EDGE_LIGHTENING_LAYOUT_KEY in fields) return null
            storedVersion
        }
        val edgeLightening = if (edgeLighteningVersion) {
            val value = fields[EDGE_LIGHTENING_KEY] ?: return null
            value.toFloatOrNull()?.takeIf { it > 0f && it <= 1f && it.toString() == value } ?: return null
        } else 0f

        val horizontalUprightVersion = recipeVersion == HORIZONTAL_UPRIGHT_VERSION
        val uprightVersion = horizontalUprightVersion || recipeVersion == ORDINARY_UPRIGHT_VERSION
        if (!horizontalUprightVersion && fields.keys.any {
                it == HORIZONTAL_UPRIGHT_KEY || it.endsWith(".$HORIZONTAL_UPRIGHT_KEY")
            }) return null
        val version = if (uprightVersion) {
            fields[ORDINARY_UPRIGHT_LAYOUT_KEY]?.takeIf { it in ordinaryUprightLayouts } ?: return null
        } else {
            if (fields.keys.any { it == UPRIGHT_KEY || it == ORDINARY_UPRIGHT_LAYOUT_KEY || it.endsWith(".$UPRIGHT_KEY") })
                return null
            recipeVersion
        }
        fun readUpright(key: String): Float? {
            val value = fields[key] ?: return 0f
            return value.toFloatOrNull()?.takeIf { it != 0f && it in -1f..1f && it.toString() == value }
        }
        val ordinaryUpright = readUpright(UPRIGHT_KEY) ?: return null
        val horizontalUpright = readUpright(HORIZONTAL_UPRIGHT_KEY) ?: return null
        val arcKeys = fields.keys.filter { it.startsWith(TEXT_PREFIX) && it.endsWith(TEXT_ARC_SUFFIX) }.toSet()
        val paragraphKeys = fields.keys.filter {
            it.startsWith(TEXT_PREFIX) && it.endsWith(TEXT_PARAGRAPH_SUFFIX)
        }.toSet()
        val frameVersion = version == FRAME_VERSION
        val paragraphVersion = version == TEXT_PARAGRAPH_VERSION
        val justificationVersion = version == JUSTIFIED_TEXT_VERSION
        val bundledFontVersion = version == BUNDLED_TEXT_FONT_VERSION
        val backdropVersion = version == TEXT_BACKDROP_VERSION
        val verticalAlignmentVersion = version == TEXT_VERTICAL_ALIGNMENT_VERSION
        val backdropKeys = fields.keys.filter {
            it.startsWith(TEXT_PREFIX) && it.endsWith(TEXT_BACKDROP_SUFFIX)
        }.toSet()
        if (!verticalAlignmentVersion && backdropVersion != backdropKeys.isNotEmpty()) return null
        val exactFonts = bundledFontVersion || backdropVersion || verticalAlignmentVersion
        val fontKeys = fields.keys.filter {
            it.startsWith(TEXT_PREFIX) && it.endsWith(TEXT_FONT_SUFFIX)
        }.toSet()
        val bundledFontNames = TextFont.entries.filter { it.bundled }.mapTo(hashSetOf()) { it.name }
        val bundledFontCount = fontKeys.count { fields[it]?.let(bundledFontNames::contains) == true }
        if ((bundledFontVersion && bundledFontCount == 0) ||
            (!exactFonts && bundledFontCount > 0)) return null
        if ((justificationVersion || exactFonts) &&
            countKeys(setOf("version")) != 1) return null
        if (exactFonts &&
            countKeys(fontKeys) != fontKeys.size) return null
        val extendedCreative = frameVersion || paragraphVersion || justificationVersion || exactFonts
        if (((paragraphVersion || justificationVersion || verticalAlignmentVersion) && paragraphKeys.isEmpty()) ||
            (!extendedCreative && paragraphKeys.isNotEmpty())) return null
        if ((version == TEXT_ARC_VERSION && arcKeys.isEmpty()) ||
            (version != TEXT_ARC_VERSION && version != STICKER_VERSION && !extendedCreative && arcKeys.isNotEmpty())) {
            return null
        }
        if (fields.keys.any { it.startsWith("$FRAME_KEY.") }) return null
        val frameWire = fields[FRAME_KEY]
        if (!justificationVersion && !exactFonts && frameVersion != (frameWire != null)) return null
        val photoFrame = if (frameWire == null) null else {
            if (countKeys(setOf(FRAME_KEY)) != 1) return null
            RegularFrame.read(frameWire) ?: return null
        }
        val styleKeys = arcKeys + paragraphKeys + backdropKeys
        if (styleKeys.isNotEmpty() &&
            countKeys(styleKeys) != styleKeys.size) return null
        val stickerFields = fields.keys.filter { it.startsWith(STICKER_PREFIX) }.toSet()
        val stickers = if (version == STICKER_VERSION || (extendedCreative && stickerFields.isNotEmpty())) {
            val size = fields[STICKER_COUNT]?.toIntOrNull() ?: return null
            if (size !in 1..StickerOverlay.LIMIT || fields[STICKER_COUNT] != size.toString() ||
                stickerFields.size != size + 1 ||
                countKeys(stickerFields) != stickerFields.size) return null
            List(size) { index -> StickerOverlay.read(fields[STICKER_PREFIX + index] ?: return null) ?: return null }
                .takeIf { layers -> layers.map(StickerOverlay::id).distinct().size == layers.size } ?: return null
        } else {
            if (stickerFields.isNotEmpty()) return null
            emptyList()
        }
        val calibratedLensVersion = version == CALIBRATED_LENS_VERSION
        val straightenVersion = version == PRECISION_STRAIGHTEN_VERSION
        val whiteBalanceVersion = version == PRECISION_WHITE_BALANCE_VERSION
        val toneVersion = version == PRECISION_TONE_VERSION
        val curveVersion = version == PRECISION_CURVE_VERSION
        val saturationVersion = version == PRECISION_SATURATION_VERSION
        val componentCurvesVersion = version == PRECISION_COMPONENT_CURVE_VERSION
        val colorMixerVersion = version == PRECISION_COLOR_MIXER_VERSION
        val mixerWire = fields[PRECISION_COLOR_MIXER_KEY]
        if (colorMixerVersion != (mixerWire != null)) return null
        val mixer = mixerWire?.let { RegularPrecisionColorMixerEdits.read(it) ?: return null }
            ?: RegularPrecisionColorMixerEdits.NEUTRAL
        val componentCurvesWire = fields[PRECISION_COMPONENT_CURVE_KEY]
        if (!colorMixerVersion && componentCurvesVersion != (componentCurvesWire != null)) return null
        val componentCurves = componentCurvesWire?.let { RegularPrecisionChannelCurvesEdits.read(it) ?: return null }
            ?: RegularPrecisionChannelCurvesEdits()
        val saturationWire = fields[PRECISION_SATURATION_KEY]
        if (!componentCurvesVersion && !colorMixerVersion && saturationVersion != (saturationWire != null)) return null
        val saturation = saturationWire?.let { RegularPrecisionSaturationEdits.read(it) ?: return null }
            ?: RegularPrecisionSaturationEdits()
        val curveWire = fields[PRECISION_CURVE_KEY]
        if (!saturationVersion && !componentCurvesVersion && !colorMixerVersion && curveVersion != (curveWire != null)) return null
        val curve = curveWire?.let { RegularPrecisionCurveEdits.read(it) ?: return null } ?: RegularPrecisionCurveEdits()
        val toneWire = fields[PRECISION_TONE_KEY]
        if (!curveVersion && !saturationVersion && !componentCurvesVersion && !colorMixerVersion && toneVersion != (toneWire != null)) return null
        val tone = toneWire?.let { RegularPrecisionToneEdits.read(it) ?: return null } ?: RegularPrecisionToneEdits()
        val whiteBalanceWire = fields[PRECISION_WHITE_BALANCE_KEY]
        if (!toneVersion && !curveVersion && !saturationVersion && !componentCurvesVersion && !colorMixerVersion && whiteBalanceVersion != (whiteBalanceWire != null)) return null
        val whiteBalance = whiteBalanceWire?.let { RegularWhiteBalanceEdits.read(it) ?: return null }
            ?: RegularWhiteBalanceEdits()
        val calibrationWire = fields[CALIBRATED_LENS_KEY]
        val calibratedVignette = fields[CALIBRATED_VIGNETTE_KEY]
        if (calibratedVignette != null && (calibrationWire == null || calibratedVignette != "1")) return null
        val calibratedFringe = fields[CALIBRATED_FRINGE_KEY]
        if (calibratedFringe != null && (calibrationWire == null || calibratedFringe != "1")) return null
        val calibratedDistortion = fields[CALIBRATED_DISTORTION_KEY]
        if (calibratedDistortion != null && (calibrationWire == null || calibratedDistortion != "1")) return null
        if (!straightenVersion && !whiteBalanceVersion && !toneVersion && !curveVersion &&
            !saturationVersion && !componentCurvesVersion && !colorMixerVersion && calibratedLensVersion != (calibrationWire != null)) return null
        if (calibrationWire != null || straightenVersion || whiteBalanceVersion || toneVersion ||
            curveVersion || saturationVersion || componentCurvesVersion || colorMixerVersion) {
            val keys = setOf("version", CALIBRATED_LENS_KEY, CALIBRATED_VIGNETTE_KEY, CALIBRATED_FRINGE_KEY,
                CALIBRATED_DISTORTION_KEY, PRECISION_LENS_KEY, PRECISION_DETAIL_KEY, PRECISION_PROFILE_KEY, PRECISION_PERSPECTIVE_KEY, PRECISION_WHITE_BALANCE_KEY, PRECISION_TONE_KEY,
                PRECISION_CURVE_KEY, PRECISION_SATURATION_KEY, PRECISION_COMPONENT_CURVE_KEY, PRECISION_COLOR_MIXER_KEY)
            if (fields.keys.any { it.startsWith("precision.") && it !in keys } ||
                countKeys(keys) != fields.keys.count { it in keys }) return null
        }
        val calibration = calibrationWire?.let { RegularLensProfile.read(it) ?: return null }
        val horizontalVersion = version == PRECISION_HORIZONTAL_VERSION
        val perspectiveVersion = horizontalVersion || version == PRECISION_PERSPECTIVE_VERSION || straightenVersion
        val perspectiveWire = fields[PRECISION_PERSPECTIVE_KEY]
        if (!calibratedLensVersion && !whiteBalanceVersion && !toneVersion && !curveVersion &&
            !saturationVersion && !componentCurvesVersion && !colorMixerVersion && perspectiveVersion != (perspectiveWire != null)) return null
        val perspective = if (perspectiveWire == null) RegularPerspectiveEdits()
            else RegularPerspectiveEdits.read(perspectiveWire) ?: return null
        if (!whiteBalanceVersion && !toneVersion && !curveVersion && !saturationVersion && !componentCurvesVersion && !colorMixerVersion &&
            straightenVersion != (perspective.straighten != 0f)) return null
        if (!calibratedLensVersion && !straightenVersion && !whiteBalanceVersion && !toneVersion &&
            !curveVersion && !saturationVersion && !componentCurvesVersion && !colorMixerVersion && horizontalVersion != (perspective.horizontal != 0f)) return null
        val profile = when (version) {
            PRECISION_PROFILE_VERSION -> fields[PRECISION_PROFILE_KEY]?.let { RegularProfileEdits.read(it) } ?: return null
            PRECISION_PERSPECTIVE_VERSION, PRECISION_HORIZONTAL_VERSION,
            CALIBRATED_LENS_VERSION, PRECISION_STRAIGHTEN_VERSION, PRECISION_WHITE_BALANCE_VERSION,
            PRECISION_TONE_VERSION, PRECISION_CURVE_VERSION, PRECISION_SATURATION_VERSION,
            PRECISION_COMPONENT_CURVE_VERSION, PRECISION_COLOR_MIXER_VERSION ->
                fields[PRECISION_PROFILE_KEY]?.let { RegularProfileEdits.read(it) ?: return null }
                ?: RegularProfileEdits()
            else -> {
                if (fields.containsKey(PRECISION_PROFILE_KEY)) return null
                RegularProfileEdits()
            }
        }
        val detail = when (version) {
            PRECISION_DETAIL_VERSION -> fields[PRECISION_DETAIL_KEY]?.let { RegularDetailEdits.read(it) } ?: return null
            PRECISION_PROFILE_VERSION, PRECISION_PERSPECTIVE_VERSION, PRECISION_HORIZONTAL_VERSION,
            CALIBRATED_LENS_VERSION, PRECISION_STRAIGHTEN_VERSION, PRECISION_WHITE_BALANCE_VERSION,
            PRECISION_TONE_VERSION, PRECISION_CURVE_VERSION, PRECISION_SATURATION_VERSION,
            PRECISION_COMPONENT_CURVE_VERSION, PRECISION_COLOR_MIXER_VERSION ->
                fields[PRECISION_DETAIL_KEY]?.let { RegularDetailEdits.read(it) ?: return null }
                ?: RegularDetailEdits()
            else -> {
                if (fields.containsKey(PRECISION_DETAIL_KEY)) return null
                RegularDetailEdits()
            }
        }
        val manualLens = when (version) {
            LEGACY_VERSION, ANCHORED_PRIVACY_VERSION, TEXT_ARC_VERSION, STICKER_VERSION,
            TEXT_PARAGRAPH_VERSION, FRAME_VERSION, JUSTIFIED_TEXT_VERSION, BUNDLED_TEXT_FONT_VERSION,
            TEXT_BACKDROP_VERSION, TEXT_VERTICAL_ALIGNMENT_VERSION -> {
                if (fields.containsKey(PRECISION_LENS_KEY)) return null
                RegularLensEdits()
            }
            PRECISION_LENS_VERSION -> fields[PRECISION_LENS_KEY]?.let { RegularLensEdits.read(it) } ?: return null
            PRECISION_DETAIL_VERSION, PRECISION_PROFILE_VERSION, PRECISION_PERSPECTIVE_VERSION,
            PRECISION_HORIZONTAL_VERSION, CALIBRATED_LENS_VERSION, PRECISION_STRAIGHTEN_VERSION, PRECISION_WHITE_BALANCE_VERSION,
            PRECISION_TONE_VERSION, PRECISION_CURVE_VERSION, PRECISION_SATURATION_VERSION,
            PRECISION_COMPONENT_CURVE_VERSION, PRECISION_COLOR_MIXER_VERSION ->
                fields[PRECISION_LENS_KEY]?.let { RegularLensEdits.read(it) ?: return null } ?: RegularLensEdits()
            else -> return null
        }
        val lens = if (calibration == null) manualLens else manualLens.copy(
            calibrationProfile = calibration, useVignetteWithCalibration = calibratedVignette != null,
            useFringeWithCalibration = calibratedFringe != null,
            useDistortionWithCalibration = calibratedDistortion != null
        )
        fun numeric(key: String, default: Float, min: Float, max: Float): Float {
            val parsed = fields[key]?.toFloatOrNull()
            return if (parsed != null && parsed.isFinite()) parsed.coerceIn(min, max) else default
        }
        fun count(key: String, max: Int): Int =
            (fields[key]?.toIntOrNull() ?: 0).coerceIn(0, max)
        var grade = Grade()
        ControlCatalog.all.forEach { control ->
            val value = numeric("control." + control.name, 0f, control.min, control.max)
            grade = control.write(grade, value)
        }
        for (channel in CurveChannel.entries) {
            val points = fields["curve." + channel.name]?.split(',') ?: continue
            if (points.size != 5) continue
            val values = points.mapNotNull { it.toFloatOrNull() }
            if (values.size == 5 && values.all { it.isFinite() && it in 0f..1f }) {
                grade = CurveMath.put(grade, channel, CurvePoints(values))
            }
        }
        val masks = ArrayList<LocalMask>()
        for (i in 0 until count("mask.count", 4)) {
            val prefix = "mask.$i."
            val kind = MaskKind.entries.firstOrNull { it.name == fields[prefix + "kind"] }
                ?: continue
            val defaultRadius = if (kind == MaskKind.BRUSH) .04f else .35f
            val strokes = ArrayList<BrushStroke>()
            for (j in 0 until count(prefix + "stroke.count", MAX_STROKES)) {
                val pairs = fields[prefix + "stroke.$j"]?.split(';')?.take(MAX_BRUSH_POINTS) ?: continue
                val points = pairs.mapNotNull { pair ->
                    val coords = pair.split(',')
                    if (coords.size != 2) return@mapNotNull null
                    val x = coords[0].toFloatOrNull()
                    val y = coords[1].toFloatOrNull()
                    if (x == null || y == null || !x.isFinite() || !y.isFinite() ||
                        x !in 0f..1f || y !in 0f..1f
                    ) null else BrushPoint(x, y)
                }
                if (points.isNotEmpty()) strokes.add(BrushStroke(points))
            }
            masks.add(LocalMask(
                kind = kind,
                centerX = numeric(prefix + "x", .5f, 0f, 1f),
                centerY = numeric(prefix + "y", .5f, 0f, 1f),
                radius = numeric(prefix + "radius", defaultRadius, .005f, .8f),
                feather = numeric(prefix + "feather", .35f, .01f, 1f),
                exposure = numeric(prefix + "exposure", 0f, -1.5f, 1.5f),
                contrast = numeric(prefix + "contrast", 0f, -1f, 1f),
                saturation = numeric(prefix + "saturation", 0f, -1f, 1f),
                strokes = strokes
            ))
        }
        fun cropFrame(key: String): CropFrame? {
            val parts = fields[key]?.split(',') ?: return null
            if (parts.size != 4) return null
            val values = parts.mapNotNull { it.toFloatOrNull() }
            if (values.size != 4 || values.any { !it.isFinite() }) return null
            return CropMath.sanitize(CropFrame(values[0], values[1], values[2], values[3]))
        }
        fun privacyGeometry(prefix: String): PhotoGeometry? {
            val anchor = prefix + "geometry."
            val rotation = fields[anchor + "rotation"]?.toIntOrNull()?.takeIf { it in 0..3 } ?: return null
            val crop = CropRatio.entries.firstOrNull { it.name == fields[anchor + "cropRatio"] }
                ?: return null
            val frame = cropFrame(anchor + "frame")
            if (fields.containsKey(anchor + "frame") && frame == null) return null
            val flipX = fields[anchor + "horizontalFlip"]?.toBooleanStrictOrNull() ?: return null
            val flipY = fields[anchor + "verticalFlip"]?.toBooleanStrictOrNull() ?: return null
            val centerX = numeric(anchor + "cropX", Float.NaN, 0f, 1f)
            val centerY = numeric(anchor + "cropY", Float.NaN, 0f, 1f)
            val straighten = numeric(anchor + "straighten", Float.NaN, -15f, 15f)
            if (!centerX.isFinite() || !centerY.isFinite() || !straighten.isFinite()) return null
            val upright = readUpright(anchor + UPRIGHT_KEY) ?: return null
            val horizontal = readUpright(anchor + HORIZONTAL_UPRIGHT_KEY) ?: return null
            return PhotoGeometry(rotation, flipX, flipY, crop, centerX, centerY, straighten, frame,
                frame != null && fields[anchor + "frame.locked"] == "true", upright, horizontal)
        }
        val privacy = ArrayList<PrivacyEdit>()
        for (i in 0 until count("privacy.count", PrivacyRaster.MAX_EDITS)) {
            val prefix = "privacy.$i."
            val kind = PrivacyKind.entries.firstOrNull { it.name == fields[prefix + "kind"] }
                ?: continue
            val strokes = ArrayList<BrushStroke>()
            for (j in 0 until count(prefix + "stroke.count", MAX_STROKES)) {
                val pairs = fields[prefix + "stroke.$j"]?.split(';')?.take(MAX_BRUSH_POINTS) ?: continue
                val points = pairs.mapNotNull { pair ->
                    val coords = pair.split(',')
                    if (coords.size != 2) return@mapNotNull null
                    val x = coords[0].toFloatOrNull()
                    val y = coords[1].toFloatOrNull()
                    if (x == null || y == null || !x.isFinite() || !y.isFinite() ||
                        x !in 0f..1f || y !in 0f..1f
                    ) null else BrushPoint(x, y)
                }
                if (points.isNotEmpty()) strokes.add(BrushStroke(points))
            }
            val hasAnchorFields = fields.keys.any { it.startsWith(prefix + "geometry.") }
            val authoringGeometry = if ((version == ANCHORED_PRIVACY_VERSION ||
                version == TEXT_ARC_VERSION || version == STICKER_VERSION || extendedCreative) && hasAnchorFields)
                privacyGeometry(prefix) ?: return null
            else null
            privacy.add(PrivacyEdit(
                kind = kind,
                centerX = numeric(prefix + "x", .5f, 0f, 1f),
                centerY = numeric(prefix + "y", .5f, 0f, 1f),
                width = numeric(prefix + "width", .45f, .02f, 1f),
                height = numeric(prefix + "height", .16f, .02f, 1f),
                strength = numeric(prefix + "strength", .65f, 0f, 1f),
                feather = numeric(prefix + "feather", .22f, 0f, .8f),
                brushSize = numeric(prefix + "brushSize", .055f, .005f, .20f),
                color = (fields[prefix + "color"]?.toIntOrNull() ?: -0x1000000) or -0x1000000,
                strokes = strokes,
                authoringGeometry = authoringGeometry
            ))
        }
        if (version == ANCHORED_PRIVACY_VERSION && privacy.none { it.authoringGeometry != null }) return null
        val frame = cropFrame("crop.frame")
        fun color(key: String, fallback: Int): Int = fields[key]?.toIntOrNull() ?: fallback
        val texts = ArrayList<TextOverlay>()
        var loadedArcs = 0
        var loadedParagraphs = 0
        var loadedJustifiedText = false
        var loadedVerticalAlignment = false
        var loadedBundledFonts = 0
        var loadedBackdrops = 0
        val textCount = count("creative.text.count", CreativeRaster.MAX_TEXT)
        if (exactFonts &&
            fontKeys != (0 until textCount).map { "$TEXT_PREFIX$it$TEXT_FONT_SUFFIX" }.toSet()) return null
        for (i in 0 until textCount) {
            val pre = "creative.text." + i + "."
            val title = try {
                String(Base64.getUrlDecoder().decode(fields[pre + "content"] ?: ""),
                    StandardCharsets.UTF_8).take(500)
            } catch (_: IllegalArgumentException) { "" }
            val arc = fields[pre + "arc"]?.let { TextArc.read(it) ?: return null }
            val paragraph = fields[pre + "paragraph"]?.let {
                TextParagraph.read(it, allowJustification = justificationVersion || exactFonts,
                    allowVerticalAlignment = verticalAlignmentVersion) ?: return null
            }
            val backdrop = fields[pre + "backdrop"]?.let { TextBackdrop.read(it) ?: return null }
            val font = TextFont.entries.firstOrNull { it.name == fields[pre + "font"] }
            if (exactFonts && font == null) return null
            if (title.isBlank()) {
                if (arc != null || paragraph != null || backdrop != null ||
                    font?.bundled == true) return null
                continue
            }
            if (font?.bundled == true) loadedBundledFonts++
            if (backdrop != null) loadedBackdrops++
            if (arc != null) loadedArcs++
            if (paragraph != null) loadedParagraphs++
            if (paragraph?.justified == true) loadedJustifiedText = true
            if (paragraph != null && paragraph.verticalAlignment != TextVerticalAlignment.CENTER) loadedVerticalAlignment = true
            texts.add(TextOverlay(
                content = title,
                font = font ?: TextFont.SANS,
                align = TextAlignment.entries.firstOrNull { it.name == fields[pre + "align"] } ?: TextAlignment.CENTER,
                x = numeric(pre + "x", .5f, 0f, 1f),
                y = numeric(pre + "y", .5f, 0f, 1f),
                width = numeric(pre + "w", .7f, .05f, 1f),
                height = numeric(pre + "h", .24f, .04f, 1f),
                rotation = numeric(pre + "rotation", 0f, -180f, 180f),
                size = numeric(pre + "size", .075f, .012f, .24f),
                color = color(pre + "color", -1),
                opacity = numeric(pre + "opacity", 1f, 0f, 1f),
                bold = fields[pre + "bold"] == "true",
                italic = fields[pre + "italic"] == "true",
                outline = numeric(pre + "outline", 0f, 0f, 1f),
                outlineColor = color(pre + "outlineColor", -0x1000000),
                shadow = numeric(pre + "shadow", 0f, 0f, 1f),
                letterSpacing = numeric(pre + "spacing", 0f, 0f, .3f),
                arc = arc,
                paragraph = paragraph,
                backdrop = backdrop
            ))
        }
        if (loadedArcs != arcKeys.size || loadedParagraphs != paragraphKeys.size ||
            loadedBundledFonts != bundledFontCount || loadedBackdrops != backdropKeys.size ||
            (!exactFonts && justificationVersion != loadedJustifiedText) ||
            verticalAlignmentVersion != loadedVerticalAlignment) return null
        val shapes = ArrayList<ShapeOverlay>()
        for (i in 0 until count("creative.shape.count", CreativeRaster.MAX_SHAPES)) {
            val pre = "creative.shape." + i + "."
            val kind = ShapeKind.entries.firstOrNull { it.name == fields[pre + "kind"] }
                ?: continue
            shapes.add(ShapeOverlay(
                kind = kind,
                x = numeric(pre + "x", .5f, 0f, 1f),
                y = numeric(pre + "y", .5f, 0f, 1f),
                width = numeric(pre + "w", .38f, .018f, 1f),
                height = numeric(pre + "h", .25f, .018f, 1f),
                rotation = numeric(pre + "rotation", 0f, -180f, 180f),
                color = color(pre + "color", -1),
                opacity = numeric(pre + "opacity", 1f, 0f, 1f),
                thickness = numeric(pre + "thickness", .009f, .002f, .10f),
                filled = fields[pre + "filled"] == "true"
            ))
        }
        val ink = ArrayList<InkStroke>()
        for (i in 0 until count("creative.ink.count", CreativeRaster.MAX_INK)) {
            val pre = "creative.ink." + i + "."
            val positions = pointRanges[pre + "points"]?.let { decodeInkPoints(content, it) } ?: continue
            if (positions.isEmpty()) continue
            ink.add(InkStroke(
                points = positions,
                color = color(pre + "color", -1),
                thickness = numeric(pre + "width", .012f, .0015f, .16f),
                opacity = numeric(pre + "opacity", 1f, 0f, 1f),
                erase = fields[pre + "erase"] == "true"
            ))
        }

        val creative = if (orderedCreative) {
            val value = fields[FRAME_SHAPE_ORDER_KEY] ?: return null
            val maxOrder = CreativeRaster.MAX_SHAPES + 1 + if (orderedInk) CreativeRaster.MAX_INK else 0
            val entries = value.split(',', limit = maxOrder + 1)
            if (entries.size > maxOrder) return null
            val order = entries.map { entry ->
                if (entry.length != 38 || entry[1] != ':') return null
                val kind = when (entry[0]) {
                    'F' -> FrameShapeKind.FRAME
                    'S' -> FrameShapeKind.SHAPE
                    'I' -> if (orderedInk) FrameShapeKind.INK else return null
                    else -> return null
                }
                val id = runCatching { UUID.fromString(entry.substring(2)) }.getOrNull() ?: return null
                FrameShapeLayer(kind, id)
            }
            val shapeIds = order.filter { it.kind == FrameShapeKind.SHAPE }.map { it.id }
            val frameIds = order.filter { it.kind == FrameShapeKind.FRAME }.map { it.id }
            val inkIds = order.filter { it.kind == FrameShapeKind.INK }.map { it.id }
            if (shapeIds.size != shapes.size || frameIds.size != (if (photoFrame == null) 0 else 1)) return null
            if (orderedInk && (inkIds.isEmpty() || inkIds.size != ink.size || ink.any { it.erase })) return null
            runCatching {
                CreativeDocument(texts,
                    if (orderedInk) ink.mapIndexed { index, stroke -> stroke.copy(id = inkIds[index]) } else ink,
                    shapes.mapIndexed { index, shape -> shape.copy(id = shapeIds[index]) },
                    stickers, photoFrame?.copy(id = frameIds.single()), order)
            }.getOrNull() ?: return null
        } else CreativeDocument(texts, ink, shapes, stickers, photoFrame)

        return EditDocument(
            grade = grade,
            quarterTurns = (fields["rotation"]?.toIntOrNull() ?: 0).mod(4),
            mirrored = fields["horizontalFlip"] == "true",
            flipVertical = fields["verticalFlip"] == "true",
            crop = CropRatio.entries.firstOrNull { it.name == fields["cropRatio"] }
                ?: CropRatio.ORIGINAL,
            cropCenterX = numeric("cropX", .5f, 0f, 1f),
            cropCenterY = numeric("cropY", .5f, 0f, 1f),
            straightenDegrees = numeric("straighten", 0f, -15f, 15f),
            masks = masks,
            privacy = privacy,
            cropFrame = frame,
            creative = creative,
            cropFrameRatioLocked = frame != null && fields["crop.frame.locked"] == "true",
            precisionLens = lens,
            precisionDetail = detail,
            precisionProfile = profile,
            precisionPerspective = perspective,
            precisionWhiteBalance = whiteBalance,
            precisionTone = tone,
            precisionCurve = curve,
            precisionSaturation = saturation,
            precisionComponentCurves = componentCurves,
            precisionColorMixer = mixer,
            verticalUpright = ordinaryUpright,
            horizontalUpright = horizontalUpright,
            edgeLightening = edgeLightening
        ).takeIf {
            (lens.isNeutral && detail.isNeutral && profile.isNeutral && perspective.isNeutral &&
                whiteBalance.isNeutral && tone.isNeutral && curve.isNeutral && saturation.isNeutral &&
                componentCurves.isNeutral && mixer.isNeutral) || it.supportsPrecisionRecipe()
        }?.takeIf {
            if (!orderedCreative && !edgeLighteningVersion && !uprightVersion && !verticalAlignmentVersion &&
                version != PRECISION_PROFILE_VERSION && !perspectiveVersion &&
                !whiteBalanceVersion && !toneVersion && !curveVersion && !saturationVersion &&
                !componentCurvesVersion && !colorMixerVersion) true else {
                val canonical = encode(it)
                canonical.length == content.length - recipeStart && content.startsWith(canonical, recipeStart)
            }
        }
    }
}
