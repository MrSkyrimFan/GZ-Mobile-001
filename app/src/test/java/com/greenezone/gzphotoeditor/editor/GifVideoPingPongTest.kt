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
