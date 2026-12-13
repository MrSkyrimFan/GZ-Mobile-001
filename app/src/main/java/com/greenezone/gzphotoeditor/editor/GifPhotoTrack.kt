package com.greenezone.gzphotoeditor.editor

import java.util.Collections

data class GifPhotoFrame(
    val id: String, val uri: String, val holdMs: Int,
    val sourceIdentity: ProMaskSourceRef? = null
) {
    init {
        require(validGifFrameId(id))
        require(uri.startsWith("content://") && uri.length in 11..4096 &&
            uri.substring(10).substringBefore('/').substringBefore('?').substringBefore('#').isNotBlank())
        require(holdMs in GifPhotoTrack.MIN_HOLD_MS..GifPhotoTrack.MAX_HOLD_MS)
    }
}

enum class GifPhotoDirection { FORWARD, REVERSE, PING_PONG, REVERSE_PING_PONG }

data class GifPhotoPlaybackFrame(val frame: GifPhotoFrame, val delayCentiseconds: Int)

private val gifFrameIdPattern = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

private fun validGifFrameId(id: String): Boolean =
    id != "00000000-0000-0000-0000-000000000000" && id.matches(gifFrameIdPattern)

/** Stable authoring identities remain separate from repeated playback occurrences. */
class GifPhotoTrack(items: List<GifPhotoFrame>) {
    init { require(items.size <= GifMath.MAX_FRAMES) }

    val frames: List<GifPhotoFrame> = Collections.unmodifiableList(ArrayList(items))

    init { require(frames.map { it.id }.toSet().size == frames.size) }

    fun withHold(id: String, holdMs: Int): GifPhotoTrack? {
        val index = indexOf(id)
        if (index < 0 || holdMs !in MIN_HOLD_MS..MAX_HOLD_MS) return null
        val frame = frames[index]
        if (holdMs == frame.holdMs) return this
        return GifPhotoTrack(frames.toMutableList().apply { set(index, frame.copy(holdMs = holdMs)) })
    }

    fun moveTo(id: String, destination: Int): GifPhotoTrack? {
        val index = indexOf(id)
        if (index < 0 || destination !in frames.indices) return null
        if (index == destination) return this
        return GifPhotoTrack(frames.toMutableList().apply { add(destination, removeAt(index)) })
    }

    fun remove(id: String): GifPhotoTrack? {
        val index = indexOf(id)
        if (index < 0) return null
        return GifPhotoTrack(frames.toMutableList().apply { removeAt(index) })
    }

    fun duplicate(id: String, duplicateId: String): GifPhotoTrack? {
        val index = indexOf(id)
        if (index < 0 || !canInsert(duplicateId)) return null
        return GifPhotoTrack(frames.toMutableList().apply { add(index + 1, frames[index].copy(id = duplicateId)) })
    }

    fun splitHold(id: String, firstMs: Int, secondId: String): GifPhotoTrack? {
        val index = indexOf(id)
        if (index < 0 || !canInsert(secondId) || firstMs !in MIN_HOLD_MS..MAX_HOLD_MS) return null
        val frame = frames[index]
        val remainder = frame.holdMs - firstMs
        if (remainder !in MIN_HOLD_MS..MAX_HOLD_MS) return null
        return GifPhotoTrack(frames.toMutableList().apply {
            set(index, frame.copy(holdMs = firstMs))
            add(index + 1, frame.copy(id = secondId, holdMs = remainder))
        })
    }

    fun trim(firstId: String, lastId: String): GifPhotoTrack? {
        val first = indexOf(firstId)
        val last = indexOf(lastId)
        if (first < 0 || last < first) return null
        if (first == 0 && last == frames.lastIndex) return this
        return GifPhotoTrack(frames.subList(first, last + 1))
    }

    /** A new URI is accepted only after reading the same verified original bytes. */
    internal fun withVerifiedSource(id: String, uri: String, identity: ProMaskSourceRef): GifPhotoTrack? {
        val index = indexOf(id)
        if (index < 0) return null
        val original = frames[index]
        if (original.sourceIdentity == null) {
            if (original.uri != uri) return null
        } else if (original.sourceIdentity != identity) return null
        val updated = try { original.copy(uri = uri, sourceIdentity = identity) }
            catch (_: IllegalArgumentException) { return null }
        if (updated == original) return this
        return GifPhotoTrack(frames.toMutableList().apply { set(index, updated) })
    }

    fun append(id: String, uri: String, holdMs: Int): GifPhotoTrack? {
        if (!canInsert(id)) return null
        val item = try { GifPhotoFrame(id, uri, holdMs) } catch (_: IllegalArgumentException) { return null }
        return GifPhotoTrack(frames + item)
    }

    /**
     * Round cumulative boundaries once on the GIF centisecond grid. A ping-pong cycle
     * includes each endpoint once, including the boundary between successive loops.
     */
    fun playback(direction: GifPhotoDirection, speedPercent: Int): List<GifPhotoPlaybackFrame> {
        require(frames.size >= 2 && speedPercent in MIN_SPEED..MAX_SPEED)
        val ordered = when (direction) {
            GifPhotoDirection.FORWARD, GifPhotoDirection.PING_PONG -> frames
            GifPhotoDirection.REVERSE, GifPhotoDirection.REVERSE_PING_PONG -> frames.asReversed()
        }
        val plan = when (direction) {
            GifPhotoDirection.PING_PONG, GifPhotoDirection.REVERSE_PING_PONG ->
                ordered + ordered.subList(1, ordered.lastIndex).asReversed()
            else -> ordered
        }
        var authoredElapsedMs = 0
        var writtenElapsedCs = 0
        return Collections.unmodifiableList(plan.map { frame ->
            authoredElapsedMs += frame.holdMs
            val boundaryCs = (authoredElapsedMs * 10 + speedPercent / 2) / speedPercent
            GifPhotoPlaybackFrame(frame, boundaryCs - writtenElapsedCs).also { writtenElapsedCs = boundaryCs }
        })
    }

    private fun canInsert(id: String): Boolean =
        frames.size < GifMath.MAX_FRAMES && validGifFrameId(id) && indexOf(id) < 0

    private fun indexOf(id: String): Int = frames.indexOfFirst { it.id == id }

    override fun equals(other: Any?): Boolean = other is GifPhotoTrack && frames == other.frames

    override fun hashCode(): Int = frames.hashCode()

    companion object {
        const val MIN_HOLD_MS = 100
        const val MAX_HOLD_MS = 1_500
        const val MIN_SPEED = 25
        const val MAX_SPEED = 400

        internal fun fromLegacy(uris: List<String>, holdMs: Int, identity: () -> String): GifPhotoTrack {
            require(uris.size <= GifMath.MAX_FRAMES && holdMs in MIN_HOLD_MS..MAX_HOLD_MS)
            // Legacy export rounds each hold independently before a native track exists.
            // Preserve that cadence when source verification or timing tools adopt the frames.
            val encodedHoldMs = GifCaptionSchedule.toTicks(holdMs) * 10
            return GifPhotoTrack(uris.map { GifPhotoFrame(identity(), it, encodedHoldMs) })
        }
    }
}
