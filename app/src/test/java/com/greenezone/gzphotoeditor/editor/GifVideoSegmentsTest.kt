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

    @Test fun exactFixedRateVisitsCanBeDuplicatedRemovedAndMoved() {
        val clip = GifVideoClip("content://fixture/video", 600, fps = 10,
            sourceTimesMs = listOf(0, 125, 250, 375, 500))
        val initial = listOf(0L, 100L, 200L, 300L, 400L, 500L)
        assertEquals(initial, clip.schedule.times)
        assertTrue(clip.canDuplicateGifFrame)
        assertTrue(clip.canRemoveSourceFrame)

        val duplicated = requireNotNull(clip.withDuplicatedGifFrame(2))
        assertEquals(listOf(0L, 100L, 200L, 200L, 300L, 400L, 500L), duplicated.schedule.times)
        assertEquals(List(7) { 100 }, duplicated.schedule.delays)
        assertNotEquals(duplicated.schedule.segments?.get(2), duplicated.schedule.segments?.get(3))

        val removed = requireNotNull(duplicated.withoutSourceFrame(3))
        assertEquals(initial, removed.schedule.times)
        assertEquals(clip.schedule.delays, removed.schedule.delays)
        val moved = requireNotNull(removed.withMovedSourceFrame(2, 1))
        assertEquals(listOf(0L, 100L, 300L, 200L, 400L, 500L), moved.schedule.times)
        assertEquals(clip.schedule.delays, moved.schedule.delays)
        assertEquals(removed.schedule.segments?.get(2), moved.schedule.segments?.get(3))

        val short = clip.copy(durationMs = 100, endMs = 100, fps = 30, sourceTimesMs = listOf(0, 33, 66))
        assertNull(short.withDuplicatedGifFrame(1))
        assertNull(short.withoutSourceFrame(1))
        assertNull(short.withMovedSourceFrame(1, 1))
        assertNull(clip.copy(pingPong = true).withMovedSourceFrame(1, 1))
    }

    @Test fun oneHeldFrameStaysLocalAcrossReorderDuplicateAndCoarserSampling() {
        val before = GifVideoSegments(listOf(GifVideoSegment(id(1), 0, 247)))
        val base = GifVideoClip("content://fixture/video", 247, speedPercent = 200,
            sourceTimesMs = listOf(0, 55, 116, 190), segments = before)
        assertEquals(listOf(30, 30, 40, 20), base.schedule.delays)
        val track = requireNotNull(before.withFrameHold(id(1), 55, 25))
        val clip = base.copy(segments = track)
        assertEquals(listOf(0L, 55L, 116L, 190L), clip.schedule.times)
        assertEquals(listOf(30, 280, 40, 20), clip.schedule.delays)
        val clock = GifPreviewClock(clip.schedule.delays)
        assertEquals(1, clock.frameAt(30))
        assertEquals(1, clock.frameAt(309))
        assertEquals(2, clock.frameAt(310))
        assertEquals(listOf(20, 40, 280, 30), clip.copy(reverse = true).schedule.delays)
        assertEquals(listOf(30, 280, 40, 20, 40, 280), clip.copy(pingPong = true).schedule.delays)

        val split = requireNotNull(track.split(id(1), 55, id(2)))
        assertNull(split.items[0].frameHolds)
        assertEquals(listOf(GifVideoFrameHold(55, 25)), split.items[1].frameHolds?.items)
        assertEquals(clip.schedule.delays, base.copy(segments = split).schedule.delays)
        val moved = requireNotNull(split.move(id(2), -1))
        val movedSchedule = base.copy(segments = moved).schedule
        assertEquals(listOf(55L, 116L, 190L, 0L), movedSchedule.times)
        assertEquals(listOf(280, 40, 30, 20), movedSchedule.delays)

        val duplicate = requireNotNull(moved.duplicate(id(2), id(3)))
        val duplicatedClip = base.copy(segments = duplicate)
        assertEquals(listOf(55L, 116L, 190L, 55L, 116L, 190L, 0L), duplicatedClip.schedule.times)
        assertEquals(listOf(280, 40, 30, 280, 30, 30, 30), duplicatedClip.schedule.delays)
        val changedCopy = requireNotNull(duplicate.withFrameHold(id(3), 55, null))
        assertTrue(changedCopy.hasFrameHolds)
        assertEquals(listOf(280, 40, 30, 30, 30, 30, 30), base.copy(segments = changedCopy).schedule.delays)
        assertEquals(moved, duplicate.remove(id(3)))

        val coarse = clip.copy(fps = 4).schedule
        assertEquals(listOf(0L, 55L), coarse.times)
        assertEquals(listOf(30, 340), coarse.delays)
        assertEquals(370, coarse.delays.sum())
        assertEquals(before, track.withFrameHold(id(1), 55, null))
    }

    @Test fun nearbyOffGridPinsKeepEveryHoldAndTheTwoTickMinimum() {
        val segment = GifVideoSegment(id(1), 0, 247, GifVideoFrameHolds(listOf(
            GifVideoFrameHold(4, 10), GifVideoFrameHold(6, 25)
        )))
        val compact = GifVideoClip("content://fixture/video", 247, fps = 4, speedPercent = 200,
            segments = GifVideoSegments(listOf(segment))).schedule
        assertEquals(listOf(0L, 4L, 6L), compact.times)
        assertEquals(listOf(20, 100, 350), compact.delays)
        assertTrue(compact.delays.all { it >= 20 })
    }

    @Test fun frameHoldsRespectExistingDurationAndFrameCountLimits() {
        val duration = GifVideoMath.MAX_CLIP_MS
        val end = GifVideoSegment(id(1), 0, duration)
        val full = GifVideoClip("content://fixture/video", duration,
            sourceTimesMs = listOf(0L), segments = GifVideoSegments(listOf(end)))
        assertTrue(GifVideoMath.valid(full))
        val tooLong = end.copy(frameHolds = GifVideoFrameHolds(listOf(GifVideoFrameHold(0, 10))))
        assertFalse(GifVideoMath.valid(full.copy(segments = GifVideoSegments(listOf(tooLong)))))
        val sampledEnd = GifVideoMath.MAX_OUTPUT_FRAMES * 1_000L / 30
        val frames = GifVideoSegment(id(2), 0, sampledEnd)
        val atCap = GifVideoClip(full.uri, sampledEnd, fps = 30, segments = GifVideoSegments(listOf(frames)))
        assertTrue(GifVideoMath.valid(atCap))
        val overflow = frames.copy(frameHolds = GifVideoFrameHolds(listOf(GifVideoFrameHold(0, 10))))
        assertFalse(GifVideoMath.valid(atCap.copy(segments = GifVideoSegments(listOf(overflow)))))
    }

    @Test fun plainHoldsKeepTrimAndOnlyLeaveTheCommittedHalfOpenRange() {
        val plain = GifVideoClip("content://fixture/video", 247, speedPercent = 200,
            sourceTimesMs = listOf(0, 55, 116, 190))
        val held = plain.copy(frameHolds = GifVideoFrameHolds(listOf(
            GifVideoFrameHold(55, 25), GifVideoFrameHold(116, 10)
        )))
        assertNull(held.schedule.segments)
        assertEquals(listOf(30, 280, 140, 20), held.schedule.delays)
        val endAtPin = GifVideoMath.trimWithinFrameBudget(held, 116, movingEnd = true)
        assertEquals(listOf(GifVideoFrameHold(55, 25)), endAtPin.frameHolds?.items)
        assertEquals(listOf(30, 280), endAtPin.schedule.delays)
        val startAtPin = GifVideoMath.trimWithinFrameBudget(held, 55, movingEnd = false)
        assertEquals(held.frameHolds, startAtPin.frameHolds)

        val crossed = GifVideoMath.trimWithinFrameBudget(held, 55, movingEnd = true)
        assertNull(crossed.frameHolds)
        val draggedBack = GifVideoMath.trimWithinFrameBudget(crossed, 247, movingEnd = true,
            gestureHolds = held.frameHolds)
        assertEquals(held, draggedBack)
        val extendedAfterCommit = GifVideoMath.trimWithinFrameBudget(crossed, 247, movingEnd = true)
        assertEquals(plain, extendedAfterCommit)
        assertEquals(listOf(30, 30, 40, 20), extendedAfterCommit.schedule.delays)

        val explicit = GifVideoSegments(listOf(GifVideoSegment(id(1), 0, 247, held.frameHolds)))
        assertFalse(GifVideoMath.valid(held.copy(segments = explicit)))
        val split = requireNotNull(explicit.split(id(1), 116, id(2)))
        assertEquals(listOf(GifVideoFrameHold(55, 25)), split.items[0].frameHolds?.items)
        assertEquals(listOf(GifVideoFrameHold(116, 10)), split.items[1].frameHolds?.items)
        val cleared = requireNotNull(explicit.withFrameHold(id(1), 55, null)).withFrameHold(id(1), 116, null)
        assertEquals(GifVideoSegments(listOf(GifVideoSegment(id(1), 0, 247))), cleared)
    }

    @Test fun reversedSourceEditsKeepTheSelectedVisitAndEverySurvivingDelay() {
        val clip = GifVideoClip("content://fixture/reversed", 700, reverse = true,
            sourceTimesMs = listOf(0L, 100L, 300L, 450L),
            frameHolds = GifVideoFrameHolds(listOf(GifVideoFrameHold(300L, 25))))
        assertEquals(listOf(450L, 300L, 100L, 0L), clip.schedule.times)
        assertEquals(listOf(250, 400, 200, 100), clip.schedule.delays)

        val duplicated = requireNotNull(clip.withDuplicatedGifFrame(1))
        val track = requireNotNull(duplicated.segments).items
        assertTrue(duplicated.reverse)
        assertEquals(listOf(450L, 300L, 300L, 100L, 0L), duplicated.schedule.times)
        assertEquals(listOf(250, 400, 400, 200, 100), duplicated.schedule.delays)
        val visits = requireNotNull(duplicated.schedule.segments)
        assertEquals(track[2].id, visits[1])
        assertEquals(track[1].id, visits[2])
        assertEquals(track[2].frameHolds, track[1].frameHolds)

        val removed = requireNotNull(clip.withoutSourceFrame(1))
        assertTrue(removed.reverse)
        assertEquals(listOf(450L, 100L, 0L), removed.schedule.times)
        assertEquals(listOf(250, 200, 100), removed.schedule.delays)
        val moved = requireNotNull(clip.withMovedSourceFrame(1, 1))
        assertTrue(moved.reverse)
        assertEquals(listOf(450L, 100L, 300L, 0L), moved.schedule.times)
        assertEquals(listOf(250, 200, 400, 100), moved.schedule.delays)
        val forward = requireNotNull(clip.copy(reverse = false).withMovedSourceFrame(2, -1))
        assertEquals(moved.schedule.times.asReversed(), forward.schedule.times)
        assertEquals(moved.schedule.delays.asReversed(), forward.schedule.delays)
        assertNull(clip.withMovedSourceFrame(0, -1))
        assertNull(clip.copy(pingPong = true).withMovedSourceFrame(1, 1))
        assertNull(clip.copy(pingPong = true).withDuplicatedGifFrame(1))
        assertNull(clip.copy(pingPong = true).withoutSourceFrame(1))
    }

    private fun id(number: Int) = "40000000-0000-4000-8000-" + number.toString().padStart(12, '0')
}
