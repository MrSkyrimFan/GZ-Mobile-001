package com.greenezone.gzphotoeditor.editor

import java.util.Collections
import java.util.UUID

enum class GifTimedOverlayKind { TEXT, COLOR_BAR }

internal enum class GifTimedOverlayLayer { BACK_CAPTION, FRONT_CAPTION, COLOR_BAR }

enum class GifCaptionPlacement { TOP, CENTER, BOTTOM }

enum class GifCaptionTone(val label: String, val color: Int) {
    WHITE("White", -1), GOLD("Gold", 0xffffd36a.toInt()), CYAN("Cyan", 0xff8ff0ff.toInt())
}

/** A held appearance change measured in output centiseconds from this caption's start. */
data class GifCaptionAppearanceKey(
    val offset: Long,
    val placement: GifCaptionPlacement,
    val tone: GifCaptionTone,
    val colorBarSize: GifColorBarSize? = null,
    val textSizePercent: Int? = null,
    val barOpacityPercent: Int? = null
) {
    init {
        require(textSizePercent == null || textSizePercent in GifTimedCaption.TEXT_SIZE_RANGE)
        require(barOpacityPercent == null || barOpacityPercent in GifTimedCaption.BAR_OPACITY_RANGE)
    }
}

class GifCaptionAppearanceKeys(keys: List<GifCaptionAppearanceKey>) {
    val items: List<GifCaptionAppearanceKey> = Collections.unmodifiableList(ArrayList(keys))

    init {
        require(items.size in 1..LIMIT)
        require(items.all { it.offset in 2..GifTimedCaption.MAX_TIME })
        require(items.zipWithNext().all { (left, right) -> right.offset - left.offset >= 2 })
    }

    override fun equals(other: Any?): Boolean = other is GifCaptionAppearanceKeys && items == other.items
    override fun hashCode(): Int = items.hashCode()

    companion object {
        const val LIMIT = 8
    }
}

data class GifColorBarSize(val widthPercent: Int, val heightPercent: Int) {
    init {
        require(widthPercent in 5..95 && heightPercent in 4..30)
    }

    internal val isDefault: Boolean get() = widthPercent == DEFAULT_WIDTH && heightPercent == DEFAULT_HEIGHT

    companion object {
        const val DEFAULT_WIDTH = 75
        const val DEFAULT_HEIGHT = 9
    }
}

/** One caption in output time, measured in GIF centiseconds. */
data class GifTimedCaption(
    val id: String,
    val text: String,
    val start: Long,
    val end: Long,
    val placement: GifCaptionPlacement = GifCaptionPlacement.BOTTOM,
    val appearanceKeys: GifCaptionAppearanceKeys? = null,
    val kind: GifTimedOverlayKind = GifTimedOverlayKind.TEXT,
    val aboveCaption: Boolean = false,
    val frontTextLayer: Boolean = false,
    val colorBarSize: GifColorBarSize? = null,
    val initialTone: GifCaptionTone = GifCaptionTone.WHITE,
    val textSizePercent: Int? = null,
    val barOpacityPercent: Int = DEFAULT_BAR_OPACITY
) {
    internal val layer: GifTimedOverlayLayer get() = when {
        kind == GifTimedOverlayKind.COLOR_BAR -> GifTimedOverlayLayer.COLOR_BAR
        frontTextLayer -> GifTimedOverlayLayer.FRONT_CAPTION
        else -> GifTimedOverlayLayer.BACK_CAPTION
    }

    init {
        require(runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false))
        require(!aboveCaption || kind == GifTimedOverlayKind.COLOR_BAR)
        require(!frontTextLayer || kind == GifTimedOverlayKind.TEXT)
        require(colorBarSize?.isDefault != true)
        require(barOpacityPercent in BAR_OPACITY_RANGE)
        require(kind == GifTimedOverlayKind.COLOR_BAR ||
            (colorBarSize == null && barOpacityPercent == DEFAULT_BAR_OPACITY &&
                appearanceKeys?.items.orEmpty().none { it.colorBarSize != null || it.barOpacityPercent != null }))
        require(textSizePercent == null || textSizePercent in TEXT_SIZE_RANGE && textSizePercent != DEFAULT_TEXT_SIZE)
        require(kind == GifTimedOverlayKind.TEXT ||
            (textSizePercent == null && appearanceKeys?.items.orEmpty().none { it.textSizePercent != null }))
        when (kind) {
            GifTimedOverlayKind.TEXT -> require(text.length in 1..MAX_TEXT && text == text.trim() &&
                text.none(Char::isISOControl) && Charsets.UTF_8.newEncoder().canEncode(text))
            GifTimedOverlayKind.COLOR_BAR -> require(text.isEmpty())
        }
        require(start in 0 until end && end <= MAX_TIME && end - start >= 2)
        require(appearanceKeys == null || appearanceKeys.items.last().offset <= end - start - 2)
    }

    companion object {
        const val DEFAULT_BAR_OPACITY = 100
        val BAR_OPACITY_RANGE = 0..100
        const val DEFAULT_TEXT_SIZE = 100
        val TEXT_SIZE_RANGE = 50..150
        const val MAX_TEXT = 100
        const val MAX_TIME = 8_640_000L
    }
}

class GifTimedCaptions(captions: List<GifTimedCaption>, stackOrder: List<String>? = null) {
    val items: List<GifTimedCaption> = Collections.unmodifiableList(ArrayList(captions))

    /** Stable cue IDs in paint order, from the source outward. Legacy tracks retain their original lanes. */
    val stackOrder: List<String>? = stackOrder?.let { Collections.unmodifiableList(ArrayList(it)) }

    init {
        require(items.size in 1..LIMIT)
        val ids = items.map { it.id }.toSet()
        require(ids.size == items.size)
        require(items.zipWithNext().all { (left, right) -> left.start <= right.start })
        val order = this.stackOrder
        if (order == null) {
            for (layer in GifTimedOverlayLayer.entries) {
                require(items.filter { it.layer == layer }.zipWithNext().all { (left, right) ->
                    left.end <= right.start
                })
            }
        } else {
            require(order.size == items.size && order.toSet() == ids)
            require(items.none { it.aboveCaption || it.frontTextLayer })
        }
    }

    val hasOverlap: Boolean get() = items.zipWithNext().any { (left, right) -> left.end > right.start }

    internal fun enableStack(): GifTimedCaptions {
        if (stackOrder != null) return this
        val order = items.sortedBy { cue ->
            when (cue.layer) {
                GifTimedOverlayLayer.COLOR_BAR -> if (cue.aboveCaption) 3 else 0
                GifTimedOverlayLayer.BACK_CAPTION -> 1
                GifTimedOverlayLayer.FRONT_CAPTION -> 2
            }
        }.map { it.id }
        return GifTimedCaptions(items.map { it.copy(aboveCaption = false, frontTextLayer = false) }, order)
    }

    internal fun moveOverlay(id: String, towardFront: Boolean): GifTimedCaptions? {
        val order = stackOrder ?: return null
        val from = order.indexOf(id)
        if (from < 0) return null
        val to = from + (if (towardFront) 1 else -1)
        if (to !in order.indices) return null
        return GifTimedCaptions(items, order.toMutableList().apply {
            this[from] = order[to]
            this[to] = id
        })
    }

    override fun equals(other: Any?): Boolean =
        other is GifTimedCaptions && items == other.items && stackOrder == other.stackOrder

    override fun hashCode(): Int = stackOrder?.let { 31 * items.hashCode() + it.hashCode() } ?: items.hashCode()

    companion object {
        const val LIMIT = 12
    }
}

internal data class GifCaptionPresentation(
    val caption: GifTimedCaption,
    val placement: GifCaptionPlacement = caption.placement,
    val tone: GifCaptionTone = caption.initialTone,
    val colorBarSize: GifColorBarSize? = caption.colorBarSize,
    val textSizePercent: Int? = caption.textSizePercent,
    val barOpacityPercent: Int = caption.barOpacityPercent
)

private fun GifTimedCaption.keyPresentations(): List<Pair<GifCaptionAppearanceKey, GifCaptionPresentation>> {
    var size = colorBarSize
    var textSize = textSizePercent
    var barOpacity = barOpacityPercent
    return appearanceKeys?.items.orEmpty().map { key ->
        key.colorBarSize?.let { size = it.takeUnless { it.isDefault } }
        key.textSizePercent?.let { percent ->
            textSize = percent.takeUnless { it == GifTimedCaption.DEFAULT_TEXT_SIZE }
        }
        key.barOpacityPercent?.let { barOpacity = it }
        key to GifCaptionPresentation(this, key.placement, key.tone, size, textSize, barOpacity)
    }
}

/** The active cues in paint order, from the source outward. */
internal data class GifCaptionStack(val layers: List<GifCaptionPresentation>) {
    val primary: GifCaptionPresentation
        get() = layers.firstOrNull { it.caption.kind == GifTimedOverlayKind.TEXT } ?: layers.first()
}

/**
 * Applies timed overlays at legal GIF delay transitions without changing source
 * timing. A split must leave at least two centiseconds on either side so generic
 * GIF decoders do not substitute their one-tick fallback.
 */
internal class GifCaptionSchedule(
    frameCount: Int,
    delayAt: (Int) -> Int,
    track: GifTimedCaptions?
) {
    constructor(frameDelaysMs: List<Int>, track: GifTimedCaptions?) :
        this(frameDelaysMs.size, frameDelaysMs::get, track)

    data class Part(val sourceIndex: Int, val start: Long, val delay: Int, val appearance: GifCaptionStack?) {
        val caption: GifTimedCaption? get() = appearance?.primary?.caption
    }

    private data class Event(val at: Long, val appearance: GifCaptionStack?)
    private data class TrackEvent(val at: Long, val slot: Int, val appearance: GifCaptionPresentation?)

    private val starts = LongArray(frameCount + 1).apply {
        for (index in 0 until frameCount) this[index + 1] = this[index] + toTicks(delayAt(index))
    }
    val duration: Long get() = starts.last()

    private val events: List<Event> = run {
        val stackOrder = track?.stackOrder
        val stackSlots = stackOrder?.withIndex()?.associate { (index, id) -> id to index }
        val requests = buildList {
            for (caption in track?.items.orEmpty()) {
                val slot = stackSlots?.getValue(caption.id) ?: caption.layer.ordinal
                add(TrackEvent(caption.start, slot, GifCaptionPresentation(caption)))
                for ((key, presentation) in caption.keyPresentations()) {
                    add(TrackEvent(caption.start + key.offset, slot, presentation))
                }
                add(TrackEvent(caption.end, slot, null))
            }
        }
        val active = mutableMapOf<Int, GifCaptionPresentation?>()
        requests.sortedBy { it.at }.fold(mutableListOf<Event>()) { accumulated, requested ->
            val boundary = snap(requested.at)
            val last = accumulated.lastOrNull()
            val closeToLast = last != null && boundary - last.at == 1L &&
                starts.binarySearch(boundary) < 0 && starts.binarySearch(last.at) < 0
            val effective = if (closeToLast) requireNotNull(last).at else boundary
            active[requested.slot] = requested.appearance
            val layers = if (stackOrder != null) {
                stackOrder.indices.mapNotNull(active::get)
            } else {
                val bar = active[GifTimedOverlayLayer.COLOR_BAR.ordinal]
                listOfNotNull(
                    bar?.takeUnless { it.caption.aboveCaption },
                    active[GifTimedOverlayLayer.BACK_CAPTION.ordinal],
                    active[GifTimedOverlayLayer.FRONT_CAPTION.ordinal],
                    bar?.takeIf { it.caption.aboveCaption }
                )
            }
            if (last?.at == effective) accumulated.removeAt(accumulated.lastIndex)
            accumulated.add(Event(effective, layers.takeIf { it.isNotEmpty() }?.let(::GifCaptionStack)))
            accumulated
        }
    }

    init {
        require(frameCount > 0)
    }

    val outputFrameCount: Int get() {
        var active: GifCaptionStack? = null
        var splits = 0
        for (event in events) {
            if (active != event.appearance && starts.binarySearch(event.at) < 0) splits++
            active = event.appearance
        }
        return starts.lastIndex + splits
    }

    fun periodParts(sourceIndex: Int): List<Part> {
        require(sourceIndex in 0 until starts.lastIndex)
        val end = starts[sourceIndex + 1]
        var start = starts[sourceIndex]
        var appearance = lastEventAt(start)?.appearance
        return buildList {
            for (event in events) {
                if (event.at <= start) continue
                if (event.at >= end) break
                if (event.appearance == appearance) continue
                add(Part(sourceIndex, start, (event.at - start).toInt(), appearance))
                start = event.at
                appearance = event.appearance
            }
            add(Part(sourceIndex, start, (end - start).toInt(), appearance))
        }
    }

    fun partAt(tick: Long): Part? {
        if (tick !in 0 until duration) return null
        val frame = frameAt(tick)
        return periodParts(frame).last { it.start <= tick }
    }

    fun previewPart(sourceIndex: Int, inspectedTick: Long? = null): Part? {
        if (sourceIndex !in 0 until starts.lastIndex) return null
        return inspectedTick?.let(::partAt)?.takeIf { it.sourceIndex == sourceIndex }
            ?: periodParts(sourceIndex).first()
    }

    fun firstPartFor(captionId: String): Part? =
        events.firstOrNull { event ->
            event.appearance?.layers?.any { it.caption.id == captionId } == true
        }?.let { partAt(it.at) }

    fun partForKey(caption: GifTimedCaption, key: GifCaptionAppearanceKey): Part? {
        val expected = caption.keyPresentations().firstOrNull { it.first == key }?.second ?: return null
        return partAt(snap(caption.start + key.offset))?.takeIf { expected in it.appearance?.layers.orEmpty() }
    }

    fun preservesSurvivingAppearances(removedFrame: Int, replacement: GifCaptionSchedule): Boolean {
        if (removedFrame !in 0 until starts.lastIndex) return false
        val cutStart = starts[removedFrame]
        val cutEnd = starts[removedFrame + 1]
        val removedDuration = cutEnd - cutStart
        if (replacement.duration != duration - removedDuration) return false

        // Appearances are constant between snapped events. Include the splice where the time mapping changes.
        val boundaries = buildSet {
            add(0L)
            add(cutStart)
            for (event in events) {
                if (event.at < cutStart) add(event.at)
                else if (event.at >= cutEnd) add(event.at - removedDuration)
            }
            for (event in replacement.events) add(event.at)
        }
        return boundaries.all { tick ->
            if (tick !in 0 until replacement.duration) true
            else {
                val originalTick = if (tick < cutStart) tick else tick + removedDuration
                lastEventAt(originalTick)?.appearance == replacement.lastEventAt(tick)?.appearance
            }
        }
    }

    fun preservesAdjacentMove(firstFrame: Int, replacement: GifCaptionSchedule): Boolean {
        if (firstFrame !in 0 until (starts.lastIndex - 1) || replacement.starts.size != starts.size ||
            replacement.duration != duration) return false
        val start = starts[firstFrame]
        val firstEnd = starts[firstFrame + 1]
        val end = starts[firstFrame + 2]
        val firstDuration = firstEnd - start
        val secondDuration = end - firstEnd
        val middle = start + secondDuration
        if (replacement.starts[firstFrame] != start || replacement.starts[firstFrame + 1] != middle ||
            replacement.starts[firstFrame + 2] != end) return false

        // The appearance is constant between events and the three time-mapping boundaries.
        val boundaries = buildSet {
            add(0L)
            add(start)
            add(middle)
            add(end)
            for (event in events) {
                add(when (event.at) {
                    in start until firstEnd -> event.at + secondDuration
                    in firstEnd until end -> event.at - firstDuration
                    else -> event.at
                })
            }
            for (event in replacement.events) add(event.at)
        }
        return boundaries.all { tick ->
            if (tick !in 0 until duration) true
            else {
                val originalTick = when (tick) {
                    in start until middle -> tick + firstDuration
                    in middle until end -> tick - secondDuration
                    else -> tick
                }
                lastEventAt(originalTick)?.appearance == replacement.lastEventAt(tick)?.appearance
            }
        }
    }

    private fun lastEventAt(tick: Long): Event? = events.lastOrNull { it.at <= tick }

    private fun snap(tick: Long): Long {
        if (tick <= 0) return 0
        if (tick >= duration) return duration
        val frame = frameAt(tick)
        val start = starts[frame]
        val end = starts[frame + 1]
        return when {
            tick - start < 2 -> start
            end - tick < 2 -> end
            else -> tick
        }
    }

    private fun frameAt(tick: Long): Int {
        val index = starts.binarySearch(tick)
        return if (index >= 0) index else -index - 2
    }

    companion object {
        fun toTicks(delayMs: Int): Int = ((delayMs.toLong() + 5) / 10).coerceAtLeast(1).toInt()
    }
}
