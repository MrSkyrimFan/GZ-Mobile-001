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
    val erase: Boolean = false,
    val id: UUID? = null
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

enum class FrameShapeKind { FRAME, SHAPE, INK }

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
            require(frame?.id == null && shapes.none { it.id != null } && strokes.none { it.id != null })
        } else {
            require(frameShapeOrder.isNotEmpty() && frameShapeOrder.map { it.id }.distinct().size == frameShapeOrder.size)
            require(frameShapeOrder.filter { it.kind == FrameShapeKind.FRAME }.map { it.id } ==
                if (frame == null) emptyList() else listOf(requireNotNull(frame.id)))
            require(frameShapeOrder.filter { it.kind == FrameShapeKind.SHAPE }.map { it.id } ==
                shapes.map { requireNotNull(it.id) })
            val inkIds = frameShapeOrder.filter { it.kind == FrameShapeKind.INK }.map { it.id }
            if (inkIds.isEmpty()) {
                // Plain and v27 keep anonymous ink and the historical CLEAR raster path.
                require(strokes.none { it.id != null })
                require(!frameIsInline || strokes.none { it.erase })
            } else {
                require(shapes.size <= CreativeRaster.MAX_SHAPES && strokes.size <= CreativeRaster.MAX_INK)
                require(inkIds == strokes.map { requireNotNull(it.id) })
                require(strokes.all(::validOrderedInk))
            }
        }
    }

    internal val hasInkOrder: Boolean
        get() = frameShapeOrder?.any { it.kind == FrameShapeKind.INK } == true

    internal val frameIsInline: Boolean
        get() {
            val order = frameShapeOrder ?: return false
            val index = order.indexOfFirst { it.kind == FrameShapeKind.FRAME }
            return index >= 0 && index < order.lastIndex
        }

    private val layerInFrontOfFrame: FrameShapeLayer?
        get() {
            val order = frameShapeOrder ?: return null
            val index = order.indexOfFirst { it.kind == FrameShapeKind.FRAME }
            return if (index < 0) null else order.getOrNull(index + 1)
        }

    internal val shapeInFrontOfFrame: UUID?
        get() = layerInFrontOfFrame?.takeIf { it.kind == FrameShapeKind.SHAPE }?.id

    internal val inkInFrontOfFrame: UUID?
        get() = layerInFrontOfFrame?.takeIf { it.kind == FrameShapeKind.INK }?.id

    private val canOrderInk: Boolean
        get() = strokes.isNotEmpty() && shapes.size <= CreativeRaster.MAX_SHAPES &&
            strokes.size <= CreativeRaster.MAX_INK && strokes.all(::validOrderedInk)

    internal val canPlaceFrameBehindInk: Boolean
        get() = frame != null && canOrderInk

    /** Identifies an ordinary drawing only when a cross-object order is actually requested. */
    private fun withIdentifiedInkOrder(): CreativeDocument {
        if (hasInkOrder) return this
        val used = (shapes.mapNotNull { it.id } + strokes.mapNotNull { it.id } + listOfNotNull(frame?.id))
            .toMutableSet()
        val identifiedShapes = shapes.map { if (it.id == null) it.copy(id = freshId(used)) else it }
        val identifiedInk = strokes.map { if (it.id == null) it.copy(id = freshId(used)) else it }
        val identifiedFrame = frame?.let { if (it.id == null) it.copy(id = freshId(used)) else it }
        val previous = frameShapeOrder ?: (identifiedShapes.map {
            FrameShapeLayer(FrameShapeKind.SHAPE, requireNotNull(it.id))
        } + listOfNotNull(identifiedFrame?.id?.let { FrameShapeLayer(FrameShapeKind.FRAME, it) }))
        val insertion = if (previous.lastOrNull()?.kind == FrameShapeKind.FRAME) previous.lastIndex else previous.size
        val order = previous.toMutableList().apply {
            addAll(insertion, identifiedInk.map { FrameShapeLayer(FrameShapeKind.INK, requireNotNull(it.id)) })
        }
        return orderedCopy(order, identifiedShapes, identifiedInk, identifiedFrame)
    }

    internal fun placeShapeAboveInk(shapeIndex: Int, inkIndex: Int): IndexedValue<CreativeDocument>? {
        if (shapeIndex !in shapes.indices || inkIndex !in strokes.indices || !canOrderInk) return null
        val identified = withIdentifiedInkOrder()
        val order = requireNotNull(identified.frameShapeOrder).toMutableList()
        val selectedId = requireNotNull(identified.shapes[shapeIndex].id)
        val inkId = requireNotNull(identified.strokes[inkIndex].id)
        val selected = FrameShapeLayer(FrameShapeKind.SHAPE, selectedId)
        order.remove(selected)
        order.add(order.indexOfFirst { it.kind == FrameShapeKind.INK && it.id == inkId } + 1, selected)
        val next = identified.orderedCopy(order)
        return IndexedValue(next.shapes.indexOfFirst { it.id == selectedId }, if (next == this) this else next)
    }

    internal fun placeFrameBehindInk(inkIndex: Int): CreativeDocument {
        if (!canPlaceFrameBehindInk || inkIndex !in strokes.indices) return this
        val identified = withIdentifiedInkOrder()
        val frameLayer = FrameShapeLayer(FrameShapeKind.FRAME, requireNotNull(identified.frame?.id))
        val target = FrameShapeLayer(FrameShapeKind.INK, requireNotNull(identified.strokes[inkIndex].id))
        val order = requireNotNull(identified.frameShapeOrder)
        val next = order.filterNot { it == frameLayer }.toMutableList()
        next.add(next.indexOf(target), frameLayer)
        return if (next == order) this else identified.copy(frameShapeOrder = next)
    }

    internal fun placeFrameBehind(shapeIndex: Int): CreativeDocument {
        val oldFrame = frame ?: return this
        if (shapeIndex !in shapes.indices || strokes.any { it.erase }) return this
        if (hasInkOrder) {
            val order = requireNotNull(frameShapeOrder).filterNot { it.kind == FrameShapeKind.FRAME }.toMutableList()
            val target = requireNotNull(shapes[shapeIndex].id)
            order.add(order.indexOfFirst { it.kind == FrameShapeKind.SHAPE && it.id == target },
                FrameShapeLayer(FrameShapeKind.FRAME, requireNotNull(oldFrame.id)))
            return if (order == frameShapeOrder) this else copy(frameShapeOrder = order)
        }
        val identifiedFrame = if (oldFrame.id == null) oldFrame.copy(id = UUID.randomUUID()) else oldFrame
        val identifiedShapes = shapes.map { if (it.id == null) it.copy(id = UUID.randomUUID()) else it }
        val order = identifiedShapes.map { FrameShapeLayer(FrameShapeKind.SHAPE, requireNotNull(it.id)) }.toMutableList()
        order.add(shapeIndex, FrameShapeLayer(FrameShapeKind.FRAME, requireNotNull(identifiedFrame.id)))
        return copy(shapes = identifiedShapes, frame = identifiedFrame, frameShapeOrder = order)
    }

    internal fun bringFrameToFront(): CreativeDocument {
        val order = frameShapeOrder ?: return this
        val frameLayer = order.singleOrNull { it.kind == FrameShapeKind.FRAME } ?: return this
        val next = order.filterNot { it == frameLayer } + frameLayer
        return if (next == order) this else copy(frameShapeOrder = next)
    }

    internal fun withFrame(next: RegularFrame?): CreativeDocument {
        if (next == frame) return this
        val order = frameShapeOrder ?: return copy(frame = next)
        val used = order.mapTo(mutableSetOf()) { it.id }
        val updated = next?.let { if (it.id == null) it.copy(id = freshId(used)) else it }
        if (updated?.id == frame?.id) return copy(frame = updated)
        val nextOrder = order.filterNot { it.kind == FrameShapeKind.FRAME }.toMutableList()
        updated?.id?.let { nextOrder.add(FrameShapeLayer(FrameShapeKind.FRAME, it)) }
        return copy(frame = updated, frameShapeOrder = nextOrder.takeIf { it.isNotEmpty() })
    }

    internal fun withShapes(next: List<ShapeOverlay>, movedIndex: Int? = null): CreativeDocument {
        if (next == shapes) return this
        val order = frameShapeOrder ?: return copy(shapes = next)
        if (!hasInkOrder) {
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
        if (next.size > CreativeRaster.MAX_SHAPES) return this
        val used = order.mapTo(mutableSetOf()) { it.id }
        val identified = next.map { if (it.id == null) it.copy(id = freshId(used)) else it }
        val oldIds = shapes.map { requireNotNull(it.id) }
        val nextIds = identified.map { requireNotNull(it.id) }
        if (nextIds.distinct().size != nextIds.size ||
            nextIds.any { id -> id !in oldIds && order.any { it.id == id } }) return this
        val nextOrder = if (movedIndex != null) {
            movedOrder(FrameShapeKind.SHAPE, oldIds, nextIds, movedIndex) ?: return this
        } else {
            if (nextIds.filter { it in oldIds } != oldIds.filter { it in nextIds }) return this
            order.filterNot { it.kind == FrameShapeKind.SHAPE && it.id !in nextIds }.toMutableList().apply {
                for ((index, id) in nextIds.withIndex()) {
                    if (id in oldIds) continue
                    val previous = nextIds.getOrNull(index - 1)
                    val following = nextIds.drop(index + 1).firstOrNull { nextId -> any { it.id == nextId } }
                    val insertion = when {
                        previous != null -> indexOfFirst { it.id == previous } + 1
                        following != null -> indexOfFirst { it.id == following }
                        else -> indexOfFirst { it.kind == FrameShapeKind.INK }.takeIf { it >= 0 } ?: size
                    }
                    add(insertion, FrameShapeLayer(FrameShapeKind.SHAPE, id))
                }
            }
        }
        return orderedCopy(nextOrder, identified)
    }

    /** Geometry/deletion preserves slots. A reorder names the original selected index. */
    internal fun withStrokes(next: List<InkStroke>, movedIndex: Int? = null): CreativeDocument {
        if (next == strokes) return this
        if (!hasInkOrder) return copy(strokes = next)
        if (next.size > CreativeRaster.MAX_INK || next.any { !validOrderedInk(it) || it.id == null }) return this
        val oldIds = strokes.map { requireNotNull(it.id) }
        val nextIds = next.map { requireNotNull(it.id) }
        if (nextIds.distinct().size != nextIds.size || nextIds.any { it !in oldIds }) return this
        val order = if (movedIndex != null) {
            movedOrder(FrameShapeKind.INK, oldIds, nextIds, movedIndex) ?: return this
        } else {
            if (nextIds != oldIds.filter { it in nextIds }) return this
            requireNotNull(frameShapeOrder).filterNot { it.kind == FrameShapeKind.INK && it.id !in nextIds }
        }
        return orderedCopy(order, nextInk = next)
    }

    /** New paint is in front of existing paint, but a terminal Frame remains above text/stickers. */
    internal fun appendInk(ink: InkStroke): CreativeDocument {
        if (strokes.size >= CreativeRaster.MAX_INK || !validOrderedInk(ink)) return this
        if (!hasInkOrder) return copy(strokes = strokes + ink.copy(id = null))
        val order = requireNotNull(frameShapeOrder).toMutableList()
        val identified = ink.copy(id = freshId(order.mapTo(mutableSetOf()) { it.id }))
        val insertion = if (order.lastOrNull()?.kind == FrameShapeKind.FRAME) order.lastIndex else order.size
        order.add(insertion, FrameShapeLayer(FrameShapeKind.INK, requireNotNull(identified.id)))
        return orderedCopy(order, nextInk = strokes + identified)
    }

    /** Fragment lineage is explicit; never guess that a fresh stroke is an Eraser fragment. */
    internal fun withErasedStrokes(result: InkMath.EraseResult): CreativeDocument {
        if (result.capacityExceeded || result.strokes == strokes) return this
        if (!hasInkOrder) return copy(strokes = result.strokes)
        if (result.replacements.map { it.original } != strokes ||
            result.replacements.flatMap { it.fragments } != result.strokes) return this
        val replacements = result.replacements.associateBy { requireNotNull(it.original.id) }
        val order = requireNotNull(frameShapeOrder).flatMap { entry ->
            if (entry.kind != FrameShapeKind.INK) listOf(entry) else {
                replacements.getValue(entry.id).fragments.map {
                    FrameShapeLayer(FrameShapeKind.INK, requireNotNull(it.id))
                }
            }
        }
        return orderedCopy(order, nextInk = result.strokes)
    }

    private fun movedOrder(
        kind: FrameShapeKind, oldIds: List<UUID>, nextIds: List<UUID>, movedIndex: Int
    ): List<FrameShapeLayer>? {
        val selected = oldIds.getOrNull(movedIndex) ?: return null
        val destination = nextIds.indexOf(selected)
        if (destination !in (movedIndex - 1)..(movedIndex + 1) || nextIds.size != oldIds.size ||
            nextIds.filterNot { it == selected } != oldIds.filterNot { it == selected }) return null
        val order = requireNotNull(frameShapeOrder)
        if (destination == movedIndex) return order
        val entry = FrameShapeLayer(kind, selected)
        val movingForward = destination > movedIndex
        val target = nextIds[destination + if (movingForward) -1 else 1]
        return order.filterNot { it == entry }.toMutableList().apply {
            val index = indexOfFirst { it.kind == kind && it.id == target }
            add(index + if (movingForward) 1 else 0, entry)
        }
    }

    private fun orderedCopy(
        order: List<FrameShapeLayer>, nextShapes: List<ShapeOverlay> = shapes,
        nextInk: List<InkStroke> = strokes, nextFrame: RegularFrame? = frame
    ): CreativeDocument {
        val shapeById = nextShapes.associateBy { requireNotNull(it.id) }
        val inkById = nextInk.associateBy { requireNotNull(it.id) }
        return copy(
            shapes = order.filter { it.kind == FrameShapeKind.SHAPE }.map { shapeById.getValue(it.id) },
            strokes = order.filter { it.kind == FrameShapeKind.INK }.map { inkById.getValue(it.id) },
            frame = nextFrame, frameShapeOrder = order.takeIf { it.isNotEmpty() }
        )
    }

    private fun validOrderedInk(ink: InkStroke): Boolean =
        !ink.erase && ink.points.size in 1..ProStrokeSampling.MAX_POINTS &&
            ink.thickness in .0015f..0.16f && ink.opacity in 0f..1f &&
            ink.points.all { it.x in 0f..1f && it.y in 0f..1f }

    private fun freshId(used: MutableSet<UUID>): UUID {
        var id: UUID
        do { id = UUID.randomUUID() } while (!used.add(id))
        return id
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
