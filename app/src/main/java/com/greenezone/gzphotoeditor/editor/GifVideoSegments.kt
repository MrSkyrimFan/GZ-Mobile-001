package com.greenezone.gzphotoeditor.editor

import java.util.Collections

data class GifVideoSegment(val id: String, val startMs: Long, val endMs: Long) {
    init {
        require(ProMath.validId(id))
        require(startMs >= 0 && endMs <= GifVideoMath.MAX_CLIP_MS &&
            endMs - startMs >= GifVideoSegments.MIN_SPAN_MS)
    }
}

/** Authored segments can repeat the same source time without sharing an edit identity. */
class GifVideoSegments(items: List<GifVideoSegment>) {
    val items: List<GifVideoSegment> = Collections.unmodifiableList(ArrayList(items))

    init {
        require(this.items.size in 1..LIMIT && this.items.map { it.id }.toSet().size == this.items.size)
    }

    internal fun split(id: String, atMs: Long, secondId: String): GifVideoSegments? {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0 || !canInsert(secondId)) return null
        val before = items[index]
        if (atMs !in (before.startMs + MIN_SPAN_MS)..(before.endMs - MIN_SPAN_MS)) return null
        return GifVideoSegments(items.toMutableList().apply {
            set(index, before.copy(endMs = atMs))
            add(index + 1, before.copy(id = secondId, startMs = atMs))
        })
    }

    internal fun duplicate(id: String, newId: String): GifVideoSegments? {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0 || !canInsert(newId)) return null
        return GifVideoSegments(items.toMutableList().apply { add(index + 1, items[index].copy(id = newId)) })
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
