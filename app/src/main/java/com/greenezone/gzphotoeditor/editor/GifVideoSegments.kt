package com.greenezone.gzphotoeditor.editor

import java.util.Collections
import java.util.UUID

data class GifVideoFrameHold(val sourceTimeMs: Long, val extraTicks: Int) {
    init {
        require(sourceTimeMs in 0 until GifVideoMath.MAX_CLIP_MS && extraTicks in MIN_TICKS..MAX_TICKS)
    }

    companion object {
        internal const val MIN_TICKS = 10
        internal const val MAX_TICKS = 150
    }
}

class GifVideoFrameHolds(items: List<GifVideoFrameHold>) {
    val items: List<GifVideoFrameHold> = Collections.unmodifiableList(ArrayList(items))

    init {
        require(this.items.size in 1..LIMIT &&
            this.items.zipWithNext().all { (before, after) -> before.sourceTimeMs < after.sourceTimeMs })
    }

    internal fun inRange(startMs: Long, endMs: Long): GifVideoFrameHolds? {
        val selected = items.filter { it.sourceTimeMs in startMs until endMs }
        return if (selected.size == items.size) this else from(selected)
    }

    override fun equals(other: Any?): Boolean = other is GifVideoFrameHolds && items == other.items
    override fun hashCode(): Int = items.hashCode()

    companion object {
        internal const val LIMIT = 20
        internal const val DEFAULT_TICKS = 25

        internal fun from(items: List<GifVideoFrameHold>): GifVideoFrameHolds? =
            items.takeIf { it.isNotEmpty() }?.let(::GifVideoFrameHolds)

        internal fun edit(
            existing: GifVideoFrameHolds?, atMs: Long, extraTicks: Int?
        ): List<GifVideoFrameHold>? {
            val updated = existing?.items.orEmpty().filterNot { it.sourceTimeMs == atMs }.toMutableList()
            if (extraTicks != null) {
                if (updated.size >= LIMIT ||
                    extraTicks !in GifVideoFrameHold.MIN_TICKS..GifVideoFrameHold.MAX_TICKS) return null
                updated.add(GifVideoFrameHold(atMs, extraTicks))
                updated.sortBy { it.sourceTimeMs }
            }
            return updated
        }
    }
}

data class GifVideoSegment(
    val id: String, val startMs: Long, val endMs: Long, val frameHolds: GifVideoFrameHolds? = null
) {
    init {
        require(ProMath.validId(id))
        require(startMs >= 0 && endMs <= GifVideoMath.MAX_CLIP_MS &&
            endMs - startMs >= GifVideoSegments.MIN_SPAN_MS)
        require(frameHolds == null || frameHolds.items.all { it.sourceTimeMs in startMs until endMs })
    }
}

/** Authored segments can repeat the same source time without sharing an edit identity. */
class GifVideoSegments(items: List<GifVideoSegment>) {
    val items: List<GifVideoSegment> = Collections.unmodifiableList(ArrayList(items))

    init {
        require(this.items.size in 1..LIMIT && this.items.map { it.id }.toSet().size == this.items.size)
    }

    internal val hasFrameHolds: Boolean get() = items.any { it.frameHolds != null }

    internal fun withFrameHold(id: String, atMs: Long, extraTicks: Int?): GifVideoSegments? {
        val index = items.indexOfFirst { it.id == id }
        val segment = items.getOrNull(index) ?: return null
        if (atMs !in segment.startMs until segment.endMs) return null
        val updated = GifVideoFrameHolds.edit(segment.frameHolds, atMs, extraTicks) ?: return null
        if (updated == segment.frameHolds?.items.orEmpty()) return this
        val holds = GifVideoFrameHolds.from(updated)
        return GifVideoSegments(items.toMutableList().apply { this[index] = segment.copy(frameHolds = holds) })
    }

    internal fun split(id: String, atMs: Long, secondId: String): GifVideoSegments? {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0 || !canInsert(secondId)) return null
        val before = items[index]
        if (atMs !in (before.startMs + MIN_SPAN_MS)..(before.endMs - MIN_SPAN_MS)) return null
        val (firstHolds, secondHolds) = before.frameHolds?.items.orEmpty().partition { it.sourceTimeMs < atMs }
        return GifVideoSegments(items.toMutableList().apply {
            set(index, before.copy(endMs = atMs, frameHolds = GifVideoFrameHolds.from(firstHolds)))
            add(index + 1, before.copy(id = secondId, startMs = atMs,
                frameHolds = GifVideoFrameHolds.from(secondHolds)))
        })
    }

    internal fun trim(id: String, startMs: Long, endMs: Long): GifVideoSegments? {
        val index = items.indexOfFirst { it.id == id }
        val segment = items.getOrNull(index) ?: return null
        if (startMs !in segment.startMs until segment.endMs ||
            endMs !in (startMs + MIN_SPAN_MS)..segment.endMs ||
            (startMs == segment.startMs && endMs == segment.endMs)) return null
        val trimmed = segment.copy(startMs = startMs, endMs = endMs,
            frameHolds = segment.frameHolds?.inRange(startMs, endMs))
        return GifVideoSegments(items.toMutableList().apply { this[index] = trimmed })
    }

    internal fun duplicate(id: String, newId: String, insertBefore: Boolean = false): GifVideoSegments? {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0 || !canInsert(newId)) return null
        val destination = if (insertBefore) index else index + 1
        return GifVideoSegments(items.toMutableList().apply { add(destination, items[index].copy(id = newId)) })
    }

    internal fun move(id: String, offset: Int): GifVideoSegments? {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0 || offset !in -1..1 || index + offset !in items.indices) return null
        return GifVideoSegments(items.toMutableList().apply { add(index + offset, removeAt(index)) })
    }

    internal fun remove(id: String): GifVideoSegments? =
        if (items.size == 1 || items.none { it.id == id }) null else GifVideoSegments(items.filterNot { it.id == id })

    private fun canInsert(id: String): Boolean =
        items.size < LIMIT && ProMath.validId(id) && items.none { it.id == id }

    override fun equals(other: Any?): Boolean = other is GifVideoSegments && items == other.items
    override fun hashCode(): Int = items.hashCode()

    companion object {
        const val LIMIT = 16
        internal const val MIN_SPAN_MS = 40L
    }
}

internal val GifVideoClip.canDuplicateGifFrame: Boolean
    get() = canRemoveSourceFrame || (isGif && fps == 0 && !pingPong)

/** Duplicate one scheduled visit only when the existing segment wire keeps every delay exact. */
internal fun GifVideoClip.withDuplicatedGifFrame(frame: Int): GifVideoClip? {
    if (!canDuplicateGifFrame) return null
    val before = schedule
    val frameStart = before.times.getOrNull(frame) ?: return null
    val segmentId = before.segments?.getOrNull(frame)
    val originalTrack = segments
    val segment = if (originalTrack == null) {
        if (endMs - startMs < GifVideoSegments.MIN_SPAN_MS) return null
        GifVideoSegment(UUID.randomUUID().toString(), startMs, endMs, frameHolds)
    } else originalTrack.items.firstOrNull { it.id == segmentId } ?: return null
    val followingSourceFrame = if (reverse) frame - 1 else frame + 1
    val frameEnd = before.times.getOrNull(followingSourceFrame)
        ?.takeIf { before.segments?.getOrNull(followingSourceFrame) == segmentId } ?: segment.endMs
    if (frameEnd - frameStart < GifVideoSegments.MIN_SPAN_MS) return null

    val track = originalTrack ?: GifVideoSegments(listOf(segment))
    val isolated = track.isolateSourceVisit(GifSourceVisit(segment.id, frameStart, frameEnd)) ?: return null
    val duplicateId = UUID.randomUUID().toString()
    val duplicated = isolated.track.duplicate(isolated.id, duplicateId, insertBefore = reverse) ?: return null
    val next = copy(segments = duplicated, frameHolds = null)
    if (!GifVideoMath.valid(next)) return null

    val after = next.schedule
    if (after.times.size != before.times.size + 1 || after.segments?.getOrNull(frame + 1) != duplicateId) return null
    for (position in after.times.indices) {
        val previous = if (position <= frame) position else position - 1
        if (after.times[position] != before.times[previous] || after.delays[position] != before.delays[previous]) return null
    }
    return next
}

internal val GifVideoClip.canRemoveSourceFrame: Boolean
    get() = !pingPong && if (fps == 0) sourceTimesMs.isNotEmpty() else !isGif

/** Remove a visit only when its surviving source times and delays can stay exact. */
internal fun GifVideoClip.withoutSourceFrame(frame: Int): GifVideoClip? {
    if (!canRemoveSourceFrame) return null
    val before = schedule
    if (before.times.size <= 1) return null
    val cutStart = before.times.getOrNull(frame) ?: return null
    val selectedId = before.segments?.getOrNull(frame)
    val originalTrack = segments
    val selected = originalTrack?.let { track -> track.items.firstOrNull { it.id == selectedId } ?: return null }
    val spanEnd = selected?.endMs ?: endMs
    val followingSourceFrame = if (reverse) frame - 1 else frame + 1
    val cutEnd = before.times.getOrNull(followingSourceFrame)
        ?.takeIf { before.segments?.getOrNull(followingSourceFrame) == selectedId } ?: spanEnd

    val next = if (originalTrack == null && (cutStart == startMs || cutEnd == endMs)) {
        val newStart = if (cutStart == startMs) cutEnd else startMs
        val newEnd = if (cutEnd == endMs) cutStart else endMs
        copy(startMs = newStart, endMs = newEnd, frameHolds = frameHolds?.inRange(newStart, newEnd))
    } else {
        val segment = selected ?: run {
            if (endMs - startMs < GifVideoSegments.MIN_SPAN_MS) return null
            GifVideoSegment(UUID.randomUUID().toString(), startMs, endMs, frameHolds)
        }
        val track = originalTrack ?: GifVideoSegments(listOf(segment))
        val remaining = when {
            cutStart == segment.startMs && cutEnd == segment.endMs -> track.remove(segment.id)
            cutStart == segment.startMs -> track.trim(segment.id, cutEnd, segment.endMs)
            cutEnd == segment.endMs -> track.trim(segment.id, segment.startMs, cutStart)
            else -> {
                val rightId = UUID.randomUUID().toString()
                track.split(segment.id, cutStart, rightId)?.trim(rightId, cutEnd, segment.endMs)
            }
        } ?: return null
        copy(segments = remaining, frameHolds = null)
    }
    if (!GifVideoMath.valid(next)) return null

    val after = next.schedule
    if (after.times.size != before.times.size - 1) return null
    for (position in after.times.indices) {
        val previous = if (position < frame) position else position + 1
        if (after.times[position] != before.times[previous] || after.delays[position] != before.delays[previous]) return null
    }
    return next
}

/** Exchange adjacent visits when every original source sample and rounded delay can stay exact. */
internal fun GifVideoClip.withMovedSourceFrame(frame: Int, offset: Int): GifVideoClip? {
    if (!canRemoveSourceFrame || (offset != -1 && offset != 1)) return null
    val before = schedule
    val destination = frame + offset
    if (frame !in before.times.indices || destination !in before.times.indices) return null
    val track = segments ?: run {
        if (endMs - startMs < GifVideoSegments.MIN_SPAN_MS) return null
        GifVideoSegments(listOf(GifVideoSegment(UUID.randomUUID().toString(), startMs, endMs, frameHolds)))
    }

    fun sourceVisit(index: Int): GifSourceVisit? {
        val id = before.segments?.getOrNull(index) ?: track.items.singleOrNull()?.id ?: return null
        val segment = track.items.firstOrNull { it.id == id } ?: return null
        val following = if (reverse) index - 1 else index + 1
        val end = before.times.getOrNull(following)
            ?.takeIf { before.segments?.getOrNull(following) == before.segments?.getOrNull(index) }
            ?: segment.endMs
        return GifSourceVisit(id, before.times[index], end)
    }

    val selected = sourceVisit(frame) ?: return null
    val neighbor = sourceVisit(destination) ?: return null
    val sourceOffset = if (reverse) -offset else offset
    // Isolate the later source visit first so an earlier visit in the same segment retains its ID.
    val later = track.isolateSourceVisit(if (sourceOffset > 0) neighbor else selected) ?: return null
    val earlier = later.track.isolateSourceVisit(if (sourceOffset > 0) selected else neighbor) ?: return null
    val selectedId = if (sourceOffset > 0) earlier.id else later.id
    val neighborId = if (sourceOffset > 0) later.id else earlier.id
    val selectedIndex = earlier.track.items.indexOfFirst { it.id == selectedId }
    if (earlier.track.items.getOrNull(selectedIndex + sourceOffset)?.id != neighborId) return null
    val moved = earlier.track.move(selectedId, sourceOffset) ?: return null
    val next = copy(segments = moved, frameHolds = null)
    if (!GifVideoMath.valid(next)) return null

    val after = next.schedule
    if (after.times.size != before.times.size || after.segments?.getOrNull(destination) != selectedId) return null
    for (index in after.times.indices) {
        val previous = when (index) {
            frame -> destination
            destination -> frame
            else -> index
        }
        if (after.times[index] != before.times[previous] || after.delays[index] != before.delays[previous]) return null
    }
    return next
}

private data class GifSourceVisit(val segmentId: String, val startMs: Long, val endMs: Long)
private data class IsolatedGifSourceVisit(val track: GifVideoSegments, val id: String)

private fun GifVideoSegments.isolateSourceVisit(visit: GifSourceVisit): IsolatedGifSourceVisit? {
    val segment = items.firstOrNull { it.id == visit.segmentId } ?: return null
    if (visit.startMs < segment.startMs || visit.endMs > segment.endMs ||
        visit.endMs - visit.startMs < GifVideoSegments.MIN_SPAN_MS) return null
    var result = this
    var id = segment.id
    if (visit.startMs > segment.startMs) {
        val splitId = UUID.randomUUID().toString()
        result = result.split(id, visit.startMs, splitId) ?: return null
        id = splitId
    }
    if (visit.endMs < segment.endMs) {
        result = result.split(id, visit.endMs, UUID.randomUUID().toString()) ?: return null
    }
    return IsolatedGifSourceVisit(result, id)
}
