package com.greenezone.gzphotoeditor.editor

import java.util.Collections
import java.util.UUID

enum class GifCaptionPlacement { TOP, CENTER, BOTTOM }

/** One caption in output time, measured in GIF centiseconds. */
data class GifTimedCaption(
    val id: String,
    val text: String,
    val start: Long,
    val end: Long,
    val placement: GifCaptionPlacement = GifCaptionPlacement.BOTTOM
) {
    init {
        require(runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false))
        require(text.length in 1..MAX_TEXT && text == text.trim() &&
            text.none(Char::isISOControl) && Charsets.UTF_8.newEncoder().canEncode(text))
        require(start in 0 until end && end <= MAX_TIME && end - start >= 2)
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
        require(items.zipWithNext().all { (left, right) -> left.end <= right.start })
    }

    override fun equals(other: Any?): Boolean = other is GifTimedCaptions && items == other.items
    override fun hashCode(): Int = items.hashCode()

    companion object {
        const val LIMIT = 12
    }
}

/**
 * Applies a timed caption at legal GIF delay transitions without changing source
 * timing. A split must leave at least two centiseconds on either side so generic
 * GIF decoders do not substitute their one-tick fallback.
 */
internal class GifCaptionSchedule(
    frameCount: Int,
    delayAt: (Int) -> Int,
    track: GifTimedCaptions
) {
    constructor(frameDelaysMs: List<Int>, track: GifTimedCaptions) :
        this(frameDelaysMs.size, frameDelaysMs::get, track)

    data class Part(val sourceIndex: Int, val start: Long, val delay: Int, val caption: GifTimedCaption?)

    private data class Event(val at: Long, val caption: GifTimedCaption?)

    private val starts = LongArray(frameCount + 1).apply {
        for (index in 0 until frameCount) this[index + 1] = this[index] + toTicks(delayAt(index))
    }
    val duration: Long get() = starts.last()

    private val events: List<Event> = buildList {
        for (caption in track.items) {
            add(Event(caption.start, caption))
            add(Event(caption.end, null))
        }
    }.fold(mutableListOf<Event>()) { accumulated, requested ->
        val boundary = snap(requested.at)
        val last = accumulated.lastOrNull()
        val closeToLast = last != null && boundary - last.at == 1L &&
            starts.binarySearch(boundary) < 0 && starts.binarySearch(last.at) < 0
        val effective = if (closeToLast) requireNotNull(last).at else boundary
        if (last?.at == effective) accumulated.removeAt(accumulated.lastIndex)
        accumulated.add(Event(effective, requested.caption))
        accumulated
    }

    init {
        require(frameCount > 0)
    }

    val outputFrameCount: Int get() {
        var active: GifTimedCaption? = null
        var splits = 0
        for (event in events) {
            if (active != event.caption && starts.binarySearch(event.at) < 0) splits++
            active = event.caption
        }
        return starts.lastIndex + splits
    }

    fun periodParts(sourceIndex: Int): List<Part> {
        require(sourceIndex in 0 until starts.lastIndex)
        val end = starts[sourceIndex + 1]
        var start = starts[sourceIndex]
        var caption = lastEventAt(start)?.caption
        return buildList {
            for (event in events) {
                if (event.at <= start) continue
                if (event.at >= end) break
                if (event.caption == caption) continue
                add(Part(sourceIndex, start, (event.at - start).toInt(), caption))
                start = event.at
                caption = event.caption
            }
            add(Part(sourceIndex, start, (end - start).toInt(), caption))
        }
    }

    fun partAt(tick: Long): Part? {
        if (tick !in 0 until duration) return null
        val frame = frameAt(tick)
        return periodParts(frame).last { it.start <= tick }
    }

    fun firstPartFor(captionId: String): Part? = events.firstOrNull { it.caption?.id == captionId }?.let {
        partAt(it.at)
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
