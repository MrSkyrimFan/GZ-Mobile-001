package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GifPhotoTrackTest {
    private val red = "content://fixture/red"
    private val blue = "content://fixture/blue"

    @Test fun adoptionGivesRepeatedSourceOccurrencesIndependentStableIds() {
        var next = 0
        val source = mutableListOf(red, blue, red)
        val track = GifPhotoTrack.fromLegacy(source, 350) { id(++next) }
        source.clear()
        assertEquals(listOf(red, blue, red), track.frames.map { it.uri })
        assertEquals(listOf(id(1), id(2), id(3)), track.frames.map { it.id })

        val longer = requireNotNull(track.withHold(id(3), 1100))
        assertEquals(listOf(350, 350, 1100), longer.frames.map { it.holdMs })
        assertEquals(listOf(350, 350, 350), track.frames.map { it.holdMs })
        assertEquals(listOf(id(1), id(2), id(3)), longer.frames.map { it.id })
        assertSame(longer, longer.withHold(id(3), 1100))
    }

    @Test fun legacyAdoptionPreservesEncodedHoldsWithoutRewritingTheDocument() {
        val cases = listOf(100 to 100, 101 to 100, 104 to 100, 105 to 110,
            109 to 110, 110 to 110, 1494 to 1490, 1495 to 1500, 1499 to 1500, 1500 to 1500)
        for ((authored, encoded) in cases) {
            val legacy = GifDocument(frames = listOf(red, blue, red), delayMs = authored)
            var next = 0
            val track = GifPhotoTrack.fromLegacy(legacy.frames, legacy.delayMs) { id(++next) }
            assertEquals("Adopted hold for $authored ms", List(3) { encoded }, track.frames.map { it.holdMs })
            assertEquals(List(3) { encoded / 10 },
                track.playback(GifPhotoDirection.FORWARD, 100).map { it.delayCentiseconds })
            assertEquals(listOf(id(1), id(2), id(3)), track.frames.map { it.id })
            assertEquals(legacy.frames, track.frames.map { it.uri })
            assertTrue(track.frames.all { it.sourceIdentity == null })
            val adopted = legacy.withPhotoTrack(track)
            assertEquals(authored, adopted.delayMs)
            assertEquals(legacy.frames, adopted.frames)
            assertNull(legacy.photoTrack)
            assertEquals(authored, legacy.delayMs)
        }
        assertThrows(IllegalArgumentException::class.java) {
            GifPhotoTrack.fromLegacy(listOf(red, blue), 99) { id(1) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            GifPhotoTrack.fromLegacy(listOf(red, blue), 1501) { id(1) }
        }
    }

    @Test fun splitPreservesTotalHoldAndDuplicateKeepDifferentFrameIdentity() {
        val original = GifPhotoTrack(listOf(frame(1, red, 590), frame(2, blue, 100)))
        assertNull(original.splitHold(id(1), 520, id(3)))
        assertNull(original.splitHold(id(1), 200, id(2)))
        val split = requireNotNull(original.splitHold(id(1), 240, id(3)))
        assertEquals(listOf(id(1), id(3), id(2)), split.frames.map { it.id })
        assertEquals(listOf(240, 350, 100), split.frames.map { it.holdMs })
        assertEquals(original.frames.sumOf { it.holdMs }, split.frames.sumOf { it.holdMs })
        val doubled = requireNotNull(split.duplicate(id(2), id(4)))
        assertEquals(frame(4, blue, 100), doubled.frames.last())
        assertEquals(frame(2, blue, 100), split.frames.last())
    }

    @Test fun trimMoveAndRemoveAddressIdsEvenWhenTheSameSourceRepeats() {
        val original = GifPhotoTrack(listOf(frame(1, red, 101), frame(2, red, 151), frame(3, blue, 305)))
        val moved = requireNotNull(original.moveTo(id(2), 2))
        assertEquals(listOf(id(1), id(3), id(2)), moved.frames.map { it.id })
        assertEquals(listOf(id(3), id(2)), moved.trim(id(3), id(2))?.frames?.map { it.id })
        assertNull(moved.trim(id(2), id(3)))
        assertSame(moved, moved.trim(id(1), id(2)))
        assertEquals(listOf(id(1), id(2)), moved.remove(id(3))?.frames?.map { it.id })
        assertEquals(listOf(id(1), id(2), id(3)), original.frames.map { it.id })
    }

    @Test fun speedsRoundCumulativeBoundariesAndPingPongDoesNotRepeatEndpoints() {
        val track = GifPhotoTrack(listOf(frame(1, red, 101), frame(2, blue, 109), frame(3, red, 120)))
        val forward = track.playback(GifPhotoDirection.FORWARD, 125)
        assertEquals(listOf(8, 9, 9), forward.map { it.delayCentiseconds })

        val ping = track.playback(GifPhotoDirection.PING_PONG, 125)
        assertEquals(listOf(id(1), id(2), id(3), id(2)), ping.map { it.frame.id })
        assertEquals(listOf(8, 9, 9, 9), ping.map { it.delayCentiseconds })

        val reverse = track.playback(GifPhotoDirection.REVERSE_PING_PONG, 125)
        assertEquals(listOf(id(3), id(2), id(1), id(2)), reverse.map { it.frame.id })
        assertEquals(listOf(10, 8, 8, 9), reverse.map { it.delayCentiseconds })
        assertEquals(listOf(id(3), id(2), id(1)), track.playback(GifPhotoDirection.REVERSE, 100).map { it.frame.id })
        assertEquals(35, reverse.sumOf { it.delayCentiseconds })
        val two = GifPhotoTrack(track.frames.take(2)).playback(GifPhotoDirection.PING_PONG, 400)
        assertEquals(listOf(id(1), id(2)), two.map { it.frame.id })
        assertEquals(listOf(3, 2), two.map { it.delayCentiseconds })
    }

    @Test fun oversizeUnknownAndInvalidRequestsCannotPublishAnEdit() {
        val frames = (1..20).map { frame(it, red, 1500) }
        val full = GifPhotoTrack(frames)
        assertNull(full.append(id(21), blue, 200))
        assertNull(full.splitHold(id(1), 750, id(21)))
        assertNull(full.duplicate(id(1), id(21)))
        assertNull(full.moveTo(id(21), 0))
        assertNull(full.withHold(id(1), 99))
        assertThrows(IllegalArgumentException::class.java) { GifPhotoTrack(frames + frames[0]) }
        assertThrows(IllegalArgumentException::class.java) { GifPhotoTrack(frames.take(1) + frames[0]) }
        assertThrows(IllegalArgumentException::class.java) { full.playback(GifPhotoDirection.FORWARD, 24) }
        assertEquals(38, full.playback(GifPhotoDirection.PING_PONG, 400).size)
        assertTrue(full.frames == frames)
        val smaller = requireNotNull(full.remove(id(1)))
        assertNull(smaller.append(id(1), "file:///tmp/unowned", 350))
        assertNull(smaller.append("00000000-0000-0000-0000-000000000000", blue, 350))
        assertEquals(20, smaller.append(id(21), blue, 350)?.frames?.size)
    }

    private fun id(value: Int) = "10000000-0000-0000-0000-" + value.toString().padStart(12, '0')

    private fun frame(value: Int, uri: String, holdMs: Int) = GifPhotoFrame(id(value), uri, holdMs)
}
