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

    @Test fun heldAppearanceKeysSplitOnlyAtTheirOutputTicksAndKeepStableCueIdentity() {
        val title = cue("Style", 3L, 24L).copy(appearanceKeys = GifCaptionAppearanceKeys(listOf(
            GifCaptionAppearanceKey(5L, GifCaptionPlacement.TOP, GifCaptionTone.GOLD),
            GifCaptionAppearanceKey(11L, GifCaptionPlacement.CENTER, GifCaptionTone.CYAN)
        )))
        val schedule = GifCaptionSchedule(listOf(100, 200), GifTimedCaptions(listOf(title)))
        val parts = schedule.periodParts(0) + schedule.periodParts(1)
        assertEquals(listOf(0L, 3L, 8L, 10L, 14L, 24L), parts.map { it.start })
        assertEquals(listOf(3, 5, 2, 4, 10, 6), parts.map { it.delay })
        assertEquals(listOf(null, title, title, title, title, null), parts.map { it.caption })
        assertEquals(listOf(null, GifCaptionTone.WHITE, GifCaptionTone.GOLD,
            GifCaptionTone.GOLD, GifCaptionTone.CYAN, null), parts.map { it.appearance?.tone })
        assertEquals(GifCaptionPlacement.TOP, parts[2].appearance?.placement)
        assertEquals(GifCaptionPlacement.CENTER, parts[4].appearance?.placement)
        assertEquals(parts[2], schedule.partForKey(title, title.appearanceKeys!!.items[0]))
        assertEquals(6, schedule.outputFrameCount)
        assertEquals(30L, schedule.duration)
    }

    @Test fun shortDuplicateOrOutOfRangeAppearanceKeysAreRejectedAndKeysAreImmutable() {
        val start = GifCaptionAppearanceKey(2L, GifCaptionPlacement.TOP, GifCaptionTone.GOLD)
        val incoming = mutableListOf(start)
        val keys = GifCaptionAppearanceKeys(incoming)
        incoming.clear()
        assertEquals(listOf(start), keys.items)
        assertThrows(IllegalArgumentException::class.java) {
            GifCaptionAppearanceKeys(listOf(start.copy(offset = 1)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GifCaptionAppearanceKeys(listOf(start, start.copy(offset = 3)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            cue("Too short", 2, 5).copy(appearanceKeys = keys)
        }
    }

    @Test fun previewKeyCannotShowAnotherAppearanceCollapsedAtTheSameSourceBoundary() {
        val earlier = GifCaptionAppearanceKey(6L, GifCaptionPlacement.TOP, GifCaptionTone.GOLD)
        val later = GifCaptionAppearanceKey(8L, GifCaptionPlacement.CENTER, GifCaptionTone.CYAN)
        val caption = cue("Collision", 3, 20).copy(appearanceKeys = GifCaptionAppearanceKeys(listOf(earlier, later)))
        val schedule = GifCaptionSchedule(listOf(100, 200), GifTimedCaptions(listOf(caption)))
        assertNull(schedule.partForKey(caption, earlier))
        val part = requireNotNull(schedule.partForKey(caption, later))
        assertEquals(10L, part.start)
        assertEquals(GifCaptionTone.CYAN, part.appearance?.tone)
        assertEquals(GifCaptionPlacement.CENTER, part.appearance?.placement)
    }

    @Test fun overlappingCaptionAndBarMergeSimultaneousKeysWithoutLosingEitherTrack() {
        val title = cue("Hi", 30, 40)
        val key = GifCaptionAppearanceKey(20, GifCaptionPlacement.TOP, GifCaptionTone.CYAN)
        val bar = GifTimedCaption(UUID.randomUUID().toString(), "", 10, 50, GifCaptionPlacement.TOP,
            GifCaptionAppearanceKeys(listOf(key)), GifTimedOverlayKind.COLOR_BAR)
        val track = GifTimedCaptions(listOf(bar, title))
        assertTrue(track.hasOverlap)
        assertTrue(runCatching { GifTimedCaptions(listOf(bar, title, cue("No", 35, 45))) }.isFailure)
        val schedule = GifCaptionSchedule(listOf(200, 200, 200), track)
        val parts = (0..2).flatMap(schedule::periodParts)
        assertEquals(6, schedule.outputFrameCount)
        assertEquals(List(6) { 10 }, parts.map { it.delay })
        assertEquals(listOf(null, bar, bar, title, bar, null), parts.map { it.caption })
        val together = parts[3]
        assertEquals(GifCaptionTone.CYAN, together.appearance?.colorBarUnderText?.tone)
        assertEquals(together, schedule.firstPartFor(title.id))
        assertEquals(together, schedule.partForKey(bar, key))
        assertEquals(bar, schedule.firstPartFor(bar.id)?.caption)
        assertNull(parts[4].appearance?.colorBarUnderText)

        val nearTitle = title.copy(start = 31)
        val mergedTick = GifCaptionSchedule(listOf(200, 200, 200), GifTimedCaptions(listOf(bar, nearTitle)))
        val mergedPart = requireNotNull(mergedTick.firstPartFor(nearTitle.id))
        assertEquals(30L, mergedPart.start)
        assertEquals(GifCaptionTone.CYAN, mergedPart.appearance?.colorBarUnderText?.tone)
        assertEquals(mergedPart, mergedTick.partForKey(bar, key))
    }

    private fun cue(text: String, start: Long, end: Long) = GifTimedCaption(UUID.randomUUID().toString(), text, start, end)
}
