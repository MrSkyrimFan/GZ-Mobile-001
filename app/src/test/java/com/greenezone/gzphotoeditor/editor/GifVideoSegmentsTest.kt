package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test

class GifVideoSegmentsTest {
    @Test fun cumulativeTimingKeepsIndependentRepeatedSegmentsAtDoubleSpeed() {
        val late = GifVideoSegment(id(1), 200, 451)
        val early = GifVideoSegment(id(2), 0, 102)
        val repeated = late.copy(id = id(3))
        val track = GifVideoSegments(listOf(late, early, repeated))
        val clip = GifVideoClip("content://fixture/video", 451, speedPercent = 200,
            sourceTimesMs = (0L..408L step 51).toList(), segments = track)
        val schedule = GifVideoMath.schedule(clip)
        assertEquals(listOf(200L, 255L, 306L, 357L, 408L, 0L, 51L, 200L, 255L, 306L, 357L, 408L),
            schedule.times)
        assertEquals(300, schedule.delays.sum())
        assertTrue(schedule.delays.all { it >= 20 })
        assertEquals(List(5) { late.id } + List(2) { early.id } + List(5) { repeated.id }, schedule.segments)

        val reverse = GifVideoMath.schedule(clip.copy(reverse = true))
        assertEquals(schedule.times.asReversed(), reverse.times)
        assertEquals(schedule.delays.asReversed(), reverse.delays)
        val ping = GifVideoMath.schedule(clip.copy(pingPong = true))
        assertEquals(schedule.times + schedule.times.drop(1).dropLast(1).asReversed(), ping.times)
        assertEquals(schedule.segments!!.size * 2 - 2, ping.segments!!.size)
    }

    @Test fun editsAddressStableIdsAndCannotExceedSourceOrOutputLimits() {
        val source = GifVideoSegment(id(1), 10, 300)
        val initial = GifVideoSegments(listOf(source))
        assertNull(initial.split(source.id, 45, id(2)))
        val split = requireNotNull(initial.split(source.id, 110, id(2)))
        assertEquals(listOf(source.copy(endMs = 110), GifVideoSegment(id(2), 110, 300)), split.items)
        val repeated = requireNotNull(split.duplicate(source.id, id(3)))
        assertEquals(listOf(id(1), id(3), id(2)), repeated.items.map { it.id })
        val moved = requireNotNull(repeated.move(id(3), 1))
        assertEquals(listOf(id(1), id(2), id(3)), moved.items.map { it.id })
        assertEquals(listOf(id(1), id(3)), requireNotNull(moved.remove(id(2))).items.map { it.id })
        assertNull(initial.remove(source.id))

        val clip = GifVideoClip("content://fixture/video", 300, startMs = 20, segments = initial)
        assertFalse(GifVideoMath.valid(clip))
        val long = (1..GifVideoSegments.LIMIT).map { GifVideoSegment(id(it), 0, 100_000) }
        assertTrue(GifVideoMath.valid(GifVideoClip(clip.uri, 100_000, segments = GifVideoSegments(long))))
        assertFalse(GifVideoMath.valid(GifVideoClip(clip.uri, 300_000, pingPong = true,
            segments = GifVideoSegments((1..16).map { GifVideoSegment(id(it), 0, 300_000) }))))
    }

    private fun id(number: Int) = "40000000-0000-4000-8000-" + number.toString().padStart(12, '0')
}
