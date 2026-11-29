package com.greenezone.gzphotoeditor.editor

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class GifTimedCaptionsTest {
    @Test fun cutsAStillAtBothAbsoluteCaptionBoundariesWithoutChangingCadence() {
        val title = cue("Demo", 3L, 24L)
        val schedule = GifCaptionSchedule(listOf(100, 200), GifTimedCaptions(listOf(title)))
        val all = schedule.periodParts(0) + schedule.periodParts(1)
        assertEquals(listOf(0, 0, 1, 1), all.map { it.sourceIndex })
        assertEquals(listOf(0L, 3L, 10L, 24L), all.map { it.start })
        assertEquals(listOf(3, 7, 14, 6), all.map { it.delay })
        assertEquals(listOf(null, title, title, null), all.map { it.caption })
        assertEquals(30L, schedule.duration)
        assertEquals(all[2], schedule.partAt(23))
        assertNull(schedule.partAt(30))
    }

    @Test fun snapsOneTickCutsAndKeepsTheNextExactCaptionAtItsRealBoundary() {
        val first = cue("One", 1, 4)
        val second = cue("Two", 5, 9)
        val third = cue("Three", 11, 16)
        val schedule = GifCaptionSchedule(listOf(100, 100), GifTimedCaptions(listOf(first, second, third)))
        val parts = schedule.periodParts(0) + schedule.periodParts(1)
        assertEquals(listOf(0L, 4L, 10L, 16L), parts.map { it.start })
        assertEquals(listOf(4, 6, 6, 4), parts.map { it.delay })
        assertEquals(listOf(first, second, third, null), parts.map { it.caption })
    }

    @Test fun shortExistingDelaysAndOutOfRangeTracksKeepTheBaseLoopExact() {
        val track = GifTimedCaptions(listOf(cue("Later", 14, 20)))
        val schedule = GifCaptionSchedule(listOf(8, 19, 31), track)
        assertEquals(listOf(1, 2, 3), (0..2).map { schedule.periodParts(it).single().delay })
        assertNull(schedule.partAt(5)?.caption)
        assertNull(schedule.partAt(-1))
    }

    @Test fun immutableCanonicalTrackRejectsDuplicateIdentitiesAndOverlappingCues() {
        val first = cue("First", 10, 20)
        val later = cue("Second", 25, 44)
        val input = mutableListOf(first, later)
        val copy = GifTimedCaptions(input)
        input.removeAt(0)
        assertEquals(listOf(first, later), copy.items)
        assertThrows(IllegalArgumentException::class.java) {
            GifTimedCaptions(listOf(first, later.copy(id = first.id)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GifTimedCaptions(listOf(first, later.copy(start = 18)))
        }
        assertThrows(IllegalArgumentException::class.java) { first.copy(text = "Bad\ncaption") }
    }

    private fun cue(text: String, start: Long, end: Long) = GifTimedCaption(UUID.randomUUID().toString(), text, start, end)
}
