package com.greenezone.gzphotoeditor.editor

import java.util.UUID

/** Normalized coordinates keep layers editable at preview and export sizes. */
data class CropFrame(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
}

enum class TextFont(val label: String, val family: String, internal val bundledVersion: String? = null) {
    SANS("Modern", "sans-serif"),
    SERIF("Classic", "serif"),
    MONO("Typewriter", "monospace"),
    SCRIPT("Script", "cursive"),
    CONDENSED("Condensed", "sans-serif-condensed"),
    HANDWRITTEN("Handwritten", "casual"),
    MEDIUM("Medium", "sans-serif-medium"),
    LIGHT("Light", "sans-serif-light"),
    HEAVY("Heavy", "sans-serif-black"),
    NOTO_NASKH_ARABIC_2_021("Noto Naskh Arabic", "noto-naskh-arabic-2.021", "2.021"),
    NOTO_SANS_DEVANAGARI_2_007("Noto Sans Devanagari", "noto-sans-devanagari-2.007", "2.007"),
    NOTO_SANS_THAI_2_002("Noto Sans Thai", "noto-sans-thai-2.002", "2.002");

    val bundled: Boolean get() = bundledVersion != null
}

enum class TextAlignment(val label: String) {
    LEFT("Left"), CENTER("Center"), RIGHT("Right")
}

data class TextOverlay(
    val content: String = "Your text",
    val x: Float = .5f,
    val y: Float = .5f,
    val width: Float = .7f,
    val height: Float = .24f,
    val rotation: Float = 0f,
    val font: TextFont = TextFont.SANS,
    val size: Float = .075f,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val color: Int = -1,
    val opacity: Float = 1f,
    val outline: Float = 0f,
    val outlineColor: Int = -0x1000000,
    val shadow: Float = 0f,
    val align: TextAlignment = TextAlignment.CENTER,
    val letterSpacing: Float = 0f,
    val arc: TextArc? = null,
    val paragraph: TextParagraph? = null,
    val backdrop: TextBackdrop? = null
)

data class InkStroke(
    val points: List<BrushPoint>,
    val color: Int = -1,
    val thickness: Float = .012f,
    val opacity: Float = 1f,
    val erase: Boolean = false
)

enum class ShapeKind(val label: String) {
    RECTANGLE("Rectangle"), ELLIPSE("Ellipse"), LINE("Line"),
    ARROW("Arrow"), TRIANGLE("Triangle"), STAR("Star")
}

data class ShapeOverlay(
    val kind: ShapeKind = ShapeKind.RECTANGLE,
    val x: Float = .5f,
    val y: Float = .5f,
    val width: Float = .38f,
    val height: Float = .25f,
    val rotation: Float = 0f,
    val color: Int = -1,
    val opacity: Float = 1f,
    val thickness: Float = .009f,
    val filled: Boolean = false,
    val id: UUID? = null
)

enum class FrameShapeKind { FRAME, SHAPE }

data class FrameShapeLayer(val kind: FrameShapeKind, val id: UUID)

data class CreativeDocument(
    val text: List<TextOverlay> = emptyList(),
    val strokes: List<InkStroke> = emptyList(),
    val shapes: List<ShapeOverlay> = emptyList(),
    val stickers: List<StickerOverlay> = emptyList(),
    val frame: RegularFrame? = null,
    val frameShapeOrder: List<FrameShapeLayer>? = null
) {
    init {
        if (frameShapeOrder == null) {
            require(frame?.id == null && shapes.none { it.id != null })
        } else {
            require(frameShapeOrder.isNotEmpty() && frameShapeOrder.map { it.id }.distinct().size == frameShapeOrder.size)
            require(frameShapeOrder.filter { it.kind == FrameShapeKind.FRAME }.map { it.id } ==
                if (frame == null) emptyList() else listOf(requireNotNull(frame.id)))
            require(frameShapeOrder.filter { it.kind == FrameShapeKind.SHAPE }.map { it.id } ==
                shapes.map { requireNotNull(it.id) })
            require(shapeInFrontOfFrame == null || strokes.none { it.erase })
        }
    }

    internal val shapeInFrontOfFrame: UUID?
        get() {
            val order = frameShapeOrder ?: return null
            val frameIndex = order.indexOfFirst { it.kind == FrameShapeKind.FRAME }
            return if (frameIndex < 0) null else order.getOrNull(frameIndex + 1)?.id
        }

    internal fun placeFrameBehind(shapeIndex: Int): CreativeDocument {
        val oldFrame = frame ?: return this
        if (shapeIndex !in shapes.indices || strokes.any { it.erase }) return this
        val identifiedFrame = if (oldFrame.id == null) oldFrame.copy(id = UUID.randomUUID()) else oldFrame
        val identifiedShapes = shapes.map { if (it.id == null) it.copy(id = UUID.randomUUID()) else it }
        val order = identifiedShapes.map { FrameShapeLayer(FrameShapeKind.SHAPE, requireNotNull(it.id)) }.toMutableList()
        order.add(shapeIndex, FrameShapeLayer(FrameShapeKind.FRAME, requireNotNull(identifiedFrame.id)))
        return copy(shapes = identifiedShapes, frame = identifiedFrame, frameShapeOrder = order)
    }

    internal fun bringFrameToFront(): CreativeDocument {
        val order = frameShapeOrder ?: return this
        val frameLayer = order.singleOrNull { it.kind == FrameShapeKind.FRAME } ?: return this
        return copy(frameShapeOrder = order.filterNot { it == frameLayer } + frameLayer)
    }

    internal fun withFrame(next: RegularFrame?): CreativeDocument {
        val order = frameShapeOrder ?: return copy(frame = next)
        val updated = next?.let { if (it.id == null) it.copy(id = UUID.randomUUID()) else it }
        if (updated?.id == frame?.id) return copy(frame = updated)
        val nextOrder = order.filter { it.kind == FrameShapeKind.SHAPE }.toMutableList()
        updated?.id?.let { nextOrder.add(FrameShapeLayer(FrameShapeKind.FRAME, it)) }
        return copy(frame = updated, frameShapeOrder = nextOrder.takeIf { it.isNotEmpty() })
    }

    internal fun withShapes(next: List<ShapeOverlay>): CreativeDocument {
        val order = frameShapeOrder ?: return copy(shapes = next)
        val identified = next.map { if (it.id == null) it.copy(id = UUID.randomUUID()) else it }
        val nextOrder = identified.map { FrameShapeLayer(FrameShapeKind.SHAPE, requireNotNull(it.id)) }.toMutableList()
        val frameIndex = order.indexOfFirst { it.kind == FrameShapeKind.FRAME }
        if (frameIndex >= 0) {
            val ids = nextOrder.mapTo(mutableSetOf()) { it.id }
            val remainingBelow = order.take(frameIndex).count { it.id in ids }
            val oldShapeIds = shapes.mapTo(mutableSetOf()) { it.id }
            val firstAbove = nextOrder.asSequence().filter { it.id in oldShapeIds }.drop(remainingBelow).firstOrNull()
            val insertAt = firstAbove?.let(nextOrder::indexOf) ?: nextOrder.size
            nextOrder.add(insertAt, order[frameIndex])
        }
        return copy(shapes = identified, frameShapeOrder = nextOrder.takeIf { it.isNotEmpty() })
    }
}

enum class SocialPreset(val label: String, val width: Int, val height: Int) {
    ORIGINAL("Original dimensions", 0, 0),
    INSTAGRAM_SQUARE("Instagram · Square", 1080, 1080),
    INSTAGRAM_PORTRAIT("Instagram · Portrait", 1080, 1350),
    INSTAGRAM_STORY("Instagram · Story / Reel cover", 1080, 1920),
    FACEBOOK_SQUARE("Facebook · Square feed", 1080, 1080),
    FACEBOOK_FEED("Facebook · Link / landscape feed", 1200, 630),
    FACEBOOK_STORY("Facebook · Story", 1080, 1920),
    TIKTOK_PHOTO("TikTok · Photo", 1080, 1920),
    YOUTUBE_THUMBNAIL("YouTube · HD thumbnail", 1280, 720),
    YOUTUBE_THUMBNAIL_4K("YouTube · 4K thumbnail", 3840, 2160),
    PINTEREST_PIN("Pinterest · Pin", 1000, 1500),
    LINKEDIN_SQUARE("LinkedIn · Square post", 1200, 1200),
    X_LANDSCAPE("X · Landscape image", 1600, 900),
    SNAPCHAT_STORY("Snapchat · Story", 1080, 1920)
}

enum class ExportPlacement(val label: String) {
    FIT("Fit entire image"), FILL("Fill frame, crop edges")
}

enum class ExportBackground(val label: String, val color: Int) {
    BLACK("Black", -0x1000000), WHITE("White", -1), TRANSPARENT("Transparent", 0)
}

enum class ImageExportFormat(val label: String, val extension: String, val mime: String) {
    JPEG("JPEG · JPG", "jpg", "image/jpeg"),
    PNG("PNG · Lossless", "png", "image/png"),
    WEBP("WebP · Small", "webp", "image/webp"),
    WEBP_LOSSLESS("WebP · Lossless", "webp", "image/webp"),
    BMP("BMP · Uncompressed", "bmp", "image/bmp"),
    TIFF("TIFF · Uncompressed", "tiff", "image/tiff"),
    PDF("PDF · Printable", "pdf", "application/pdf")
}

data class ExportPixelSize(val width: Int, val height: Int) {
    val pixels: Long get() = width.toLong() * height

    init { require(width in 1..MAX_EDGE && height in 1..MAX_EDGE && pixels <= MAX_PIXELS) }

    companion object {
        const val MAX_EDGE = 5_000
        const val MAX_PIXELS = 24_000_000L
    }
}

data class ExportSettings(
    val format: ImageExportFormat = ImageExportFormat.JPEG,
    val preset: SocialPreset = SocialPreset.ORIGINAL,
    val placement: ExportPlacement = ExportPlacement.FIT,
    val background: ExportBackground = ExportBackground.BLACK,
    val quality: Int = 95,
    val customSize: ExportPixelSize? = null
) {
    init { require(customSize == null || preset == SocialPreset.ORIGINAL) }
}
