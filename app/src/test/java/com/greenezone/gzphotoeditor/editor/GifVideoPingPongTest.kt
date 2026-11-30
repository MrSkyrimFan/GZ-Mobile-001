package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test

class GifVideoPingPongTest {
    @Test fun variableRateReturnPreservesHoldsAndDoesNotRepeatTurnarounds() {
        val original = GifVideoClip("content://fixture/movie", 150, sourceTimesMs = listOf(0, 30, 80, 110))
        assertEquals(listOf(0L, 30L, 80L, 110L), GifVideoMath.frameTimesMs(original))
        val both = original.copy(pingPong = true)
        assertEquals(listOf(0L, 30L, 80L, 110L, 80L, 30L), GifVideoMath.frameTimesMs(both))
        assertEquals(listOf(30, 50, 30, 40, 30, 50), GifVideoMath.frameDelaysMs(both))
        val reverse = both.copy(reverse = true)
        assertEquals(listOf(110L, 80L, 30L, 0L, 30L, 80L), GifVideoMath.frameTimesMs(reverse))
        assertEquals(listOf(40, 30, 50, 30, 50, 30), GifVideoMath.frameDelaysMs(reverse))
        assertEquals(230, GifVideoMath.frameDelaysMs(reverse).sum())
    }

    @Test fun liveReverseKeepsEachPingPongVisitAndItsExactSegmentWhilePausedReverseStillRestarts() {
        fun segmentId(index: Int) = "00000000-0000-4000-8000-00000000000$index"
        val track = GifVideoSegments(listOf(
            GifVideoSegment(segmentId(1), 0, 60),
            GifVideoSegment(segmentId(2), 60, 130, GifVideoFrameHolds(listOf(GifVideoFrameHold(60, 10)))),
            GifVideoSegment(segmentId(3), 130, 230),
            GifVideoSegment(segmentId(4), 60, 130)
        ))
        val forward = GifVideoClip("content://fixture/movie", 230, sourceTimesMs = listOf(0, 60, 130),
            pingPong = true, segments = track)
        val reverse = forward.copy(reverse = true)
        val anchors = listOf(3, 2, 1, 0, 5, 4)
        for (index in anchors.indices) {
            val mapped = GifVideoMath.reverseStartFrame(forward, index, playing = true)
            assertEquals(anchors[index], mapped)
            assertEquals(index, GifVideoMath.reverseStartFrame(reverse, mapped, playing = true))
            assertEquals(forward.schedule.times[index], reverse.schedule.times[mapped])
            assertEquals(forward.schedule.delays[index], reverse.schedule.delays[mapped])
            assertEquals(forward.schedule.segments?.get(index), reverse.schedule.segments?.get(mapped))
            assertEquals(0, GifVideoMath.reverseStartFrame(forward, index, playing = false))
        }
        assertEquals(listOf(60, 170, 100, 70, 100, 170), forward.schedule.delays)
        assertEquals(listOf(70, 100, 170, 60, 170, 100), reverse.schedule.delays)
        assertEquals(0, GifVideoMath.reverseStartFrame(forward.copy(pingPong = false), 0, playing = true))
        assertEquals(2, GifVideoMath.reverseStartFrame(forward.copy(pingPong = false), 1, playing = true))
        val two = GifVideoClip("content://fixture/two", 120, sourceTimesMs = listOf(0, 60), pingPong = true)
        assertEquals(1, GifVideoMath.reverseStartFrame(two, 0, playing = true))
        assertEquals(0, GifVideoMath.reverseStartFrame(two, 1, playing = true))
    }

    @Test fun clipLengthAndBothTrimHandlesKeepTheExistingOutputFrameLimit() {
        val clip = GifVideoClip("content://fixture/movie", 3_000_000L, endMs = 1_500_000L, fps = 30, pingPong = true)
        val expanded = GifVideoMath.trimWithinFrameBudget(clip, clip.durationMs, movingEnd = true)
        assertTrue(GifVideoMath.valid(expanded))
        assertTrue(GifVideoMath.frameCount(expanded) <= GifVideoMath.MAX_OUTPUT_FRAMES)
        assertFalse(GifVideoMath.fitsFrameBudget(clip.copy(endMs = clip.durationMs)))

        val stamps = List(100_000) { it * 30L }
        val variable = clip.copy(startMs = 1_000_000L, endMs = 2_800_000L, fps = 0, sourceTimesMs = stamps)
        assertTrue(GifVideoMath.valid(variable))
        val startExtended = GifVideoMath.trimWithinFrameBudget(variable, 0, movingEnd = false)
        assertTrue(startExtended.startMs in 1 until variable.startMs)
        assertTrue(GifVideoMath.frameCount(startExtended) <= GifVideoMath.MAX_OUTPUT_FRAMES)
        assertFalse(GifVideoMath.fitsFrameBudget(startExtended.copy(startMs = startExtended.startMs - 1)))
    }

    @Test fun twoFramesKeepOneOfEachEndpointAndRoutingUsesOwnedBitmap() {
        val original = GifVideoClip("content://fixture/movie", 60, sourceTimesMs = listOf(0, 30))
        val both = original.copy(pingPong = true)
        assertEquals(listOf(0L, 30L), GifVideoMath.frameTimesMs(both))
        assertEquals(GifPreviewRoute.BITMAP_RETRIEVER, GifDocument(video = both).previewRoute(true, false))
        assertFalse(supportsBorrowedGifArgb(GifDocument(video = both)))
    }
}
