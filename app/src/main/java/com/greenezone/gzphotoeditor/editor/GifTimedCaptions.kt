package com.greenezone.gzphotoeditor.editor

import java.util.Collections
import java.util.UUID

enum class GifTimedOverlayKind { TEXT, COLOR_BAR }

enum class GifCaptionPlacement { TOP, CENTER, BOTTOM }

enum class GifCaptionTone(val label: String, val color: Int) {
    WHITE("White", -1), GOLD("Gold", 0xffffd36a.toInt()), CYAN("Cyan", 0xff8ff0ff.toInt())
}

/** A held appearance change measured in output centiseconds from this caption's start. */
data class GifCaptionAppearanceKey(
    val offset: Long,
    val placement: GifCaptionPlacement,
    val tone: GifCaptionTone
)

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

/** One caption in output time, measured in GIF centiseconds. */
data class GifTimedCaption(
    val id: String,
    val text: String,
    val start: Long,
    val end: Long,
    val placement: GifCaptionPlacement = GifCaptionPlacement.BOTTOM,
    val appearanceKeys: GifCaptionAppearanceKeys? = null,
    val kind: GifTimedOverlayKind = GifTimedOverlayKind.TEXT,
    val aboveCaption: Boolean = false
) {
    init {
        require(runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false))
        require(!aboveCaption || kind == GifTimedOverlayKind.COLOR_BAR)
        when (kind) {
            GifTimedOverlayKind.TEXT -> require(text.length in 1..MAX_TEXT && text == text.trim() &&
                text.none(Char::isISOControl) && Charsets.UTF_8.newEncoder().canEncode(text))
            GifTimedOverlayKind.COLOR_BAR -> require(text.isEmpty())
        }
        require(start in 0 until end && end <= MAX_TIME && end - start >= 2)
        require(appearanceKeys == null || appearanceKeys.items.last().offset <= end - start - 2)
    }

    companion object {
        const val MAX_TEXT = 100
        const val MAX_TIME = 8_640_000L
    }
}

class GifTimedCaptions(captions: List<GifTimedCaption>) {
    val items: List<GifTimedCaption> = Collections.unmodifiableList(ArrayList(captions))

    init {
        require(items.size in 1..LIMIT)
        require(items.map { it.id }.toSet().size == items.size)
        require(items.zipWithNext().all { (left, right) -> left.start <= right.start })
        for (kind in GifTimedOverlayKind.entries) {
            require(items.filter { it.kind == kind }.zipWithNext().all { (left, right) ->
                left.end <= right.start
            })
        }
    }

    val hasOverlap: Boolean get() = items.zipWithNext().any { (left, right) -> left.end > right.start }

    override fun equals(other: Any?): Boolean = other is GifTimedCaptions && items == other.items
    override fun hashCode(): Int = items.hashCode()

    companion object {
        const val LIMIT = 12
    }
}

internal data class GifCaptionPresentation(
    val caption: GifTimedCaption,
    val placement: GifCaptionPlacement = caption.placement,
    val tone: GifCaptionTone = GifCaptionTone.WHITE,
    val colorBar: GifCaptionPresentation? = null
) {
    init {
        require(colorBar == null || (caption.kind == GifTimedOverlayKind.TEXT &&
            colorBar.caption.kind == GifTimedOverlayKind.COLOR_BAR && colorBar.colorBar == null))
    }

    val colorBarUnderText: GifCaptionPresentation? get() = colorBar?.takeUnless { it.caption.aboveCaption }
    val colorBarAboveText: GifCaptionPresentation? get() = colorBar?.takeIf { it.caption.aboveCaption }

    fun hasCue(id: String): Boolean = caption.id == id || colorBar?.caption?.id == id

    fun hasAppearance(expected: GifCaptionPresentation): Boolean =
        copy(colorBar = null) == expected || colorBar == expected
}

/**
 * Applies a timed caption at legal GIF delay transitions without changing source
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

    data class Part(val sourceIndex: Int, val start: Long, val delay: Int, val appearance: GifCaptionPresentation?) {
        val caption: GifTimedCaption? get() = appearance?.caption
    }

    private data class Event(val at: Long, val appearance: GifCaptionPresentation?)
    private data class TrackEvent(val at: Long, val kind: GifTimedOverlayKind, val appearance: GifCaptionPresentation?)

    private val starts = LongArray(frameCount + 1).apply {
        for (index in 0 until frameCount) this[index + 1] = this[index] + toTicks(delayAt(index))
    }
    val duration: Long get() = starts.last()

    private val events: List<Event> = run {
        val requests = buildList {
            for (caption in track?.items.orEmpty()) {
                add(TrackEvent(caption.start, caption.kind, GifCaptionPresentation(caption)))
                caption.appearanceKeys?.items?.forEach { key ->
                    add(TrackEvent(caption.start + key.offset, caption.kind,
                        GifCaptionPresentation(caption, key.placement, key.tone)))
                }
                add(TrackEvent(caption.end, caption.kind, null))
            }
        }
        var activeText: GifCaptionPresentation? = null
        var activeBar: GifCaptionPresentation? = null
        requests.sortedBy { it.at }.fold(mutableListOf<Event>()) { accumulated, requested ->
            val boundary = snap(requested.at)
            val last = accumulated.lastOrNull()
            val closeToLast = last != null && boundary - last.at == 1L &&
                starts.binarySearch(boundary) < 0 && starts.binarySearch(last.at) < 0
            val effective = if (closeToLast) requireNotNull(last).at else boundary
            when (requested.kind) {
                GifTimedOverlayKind.TEXT -> activeText = requested.appearance
                GifTimedOverlayKind.COLOR_BAR -> activeBar = requested.appearance
            }
            if (last?.at == effective) accumulated.removeAt(accumulated.lastIndex)
            accumulated.add(Event(effective, activeText?.copy(colorBar = activeBar) ?: activeBar))
            accumulated
        }
    }

    init {
        require(frameCount > 0)
    }

    val outputFrameCount: Int get() {
        var active: GifCaptionPresentation? = null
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

    fun firstPartFor(captionId: String): Part? = events.firstOrNull { it.appearance?.hasCue(captionId) == true }?.let {
        partAt(it.at)
    }

    fun partForKey(caption: GifTimedCaption, key: GifCaptionAppearanceKey): Part? {
        val expected = GifCaptionPresentation(caption, key.placement, key.tone)
        return partAt(snap(caption.start + key.offset))?.takeIf { it.appearance?.hasAppearance(expected) == true }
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
