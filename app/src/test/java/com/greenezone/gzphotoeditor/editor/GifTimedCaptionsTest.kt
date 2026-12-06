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
            GifCaptionTone.GOLD, GifCaptionTone.CYAN, null), parts.map { it.appearance?.primary?.tone })
        assertEquals(GifCaptionPlacement.TOP, parts[2].appearance?.primary?.placement)
        assertEquals(GifCaptionPlacement.CENTER, parts[4].appearance?.primary?.placement)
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
        assertEquals(GifCaptionTone.CYAN, part.appearance?.primary?.tone)
        assertEquals(GifCaptionPlacement.CENTER, part.appearance?.primary?.placement)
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
        assertEquals(listOf(bar, title), together.appearance?.layers?.map { it.caption })
        assertEquals(GifCaptionTone.CYAN, together.appearance?.layers?.first()?.tone)
        assertEquals(together, schedule.firstPartFor(title.id))
        assertEquals(together, schedule.partForKey(bar, key))
        assertEquals(bar, schedule.firstPartFor(bar.id)?.caption)
        assertEquals(listOf(bar), parts[4].appearance?.layers?.map { it.caption })

        val nearTitle = title.copy(start = 31)
        val mergedTick = GifCaptionSchedule(listOf(200, 200, 200), GifTimedCaptions(listOf(bar, nearTitle)))
        val mergedPart = requireNotNull(mergedTick.firstPartFor(nearTitle.id))
        assertEquals(30L, mergedPart.start)
        assertEquals(listOf(bar, nearTitle), mergedPart.appearance?.layers?.map { it.caption })
        assertEquals(GifCaptionTone.CYAN, mergedPart.appearance?.layers?.first()?.tone)
        assertEquals(mergedPart, mergedTick.partForKey(bar, key))
    }

    @Test fun twoTextLayersKeepIndependentKeysAndEndingsUnderTheExistingBarOrder() {
        val backKey = GifCaptionAppearanceKey(8, GifCaptionPlacement.TOP, GifCaptionTone.GOLD)
        val frontKey = GifCaptionAppearanceKey(4, GifCaptionPlacement.TOP, GifCaptionTone.CYAN)
        val moveFront = GifCaptionAppearanceKey(22, GifCaptionPlacement.BOTTOM, GifCaptionTone.CYAN)
        val back = cue("Back", 4, 38).copy(appearanceKeys = GifCaptionAppearanceKeys(listOf(backKey)))
        val front = cue("Front", 8, 44).copy(frontTextLayer = true,
            appearanceKeys = GifCaptionAppearanceKeys(listOf(frontKey, moveFront)))
        val bar = GifTimedCaption(UUID.randomUUID().toString(), "", 2, 48, GifCaptionPlacement.TOP,
            kind = GifTimedOverlayKind.COLOR_BAR, aboveCaption = true)
        val track = GifTimedCaptions(listOf(bar, back, front))
        val delays = listOf(200, 200, 200)
        val schedule = GifCaptionSchedule(delays, track)
        val parts = delays.indices.flatMap(schedule::periodParts)

        assertEquals(listOf(0L, 2L, 4L, 8L, 12L, 20L, 30L, 38L, 40L, 44L, 48L), parts.map { it.start })
        assertEquals(listOf(2, 2, 4, 4, 8, 10, 8, 2, 4, 4, 12), parts.map { it.delay })
        assertEquals(parts.size, schedule.outputFrameCount)
        assertEquals(60L, schedule.duration)
        assertEquals(parts[2], schedule.firstPartFor(back.id))
        assertEquals(parts[3], schedule.firstPartFor(front.id))
        assertEquals(parts[4], schedule.partForKey(back, backKey))
        assertEquals(parts[4], schedule.partForKey(front, frontKey))
        assertEquals(parts[6], schedule.partForKey(front, moveFront))
        val together = requireNotNull(parts[4].appearance).layers
        assertEquals(listOf(back, front, bar), together.map { it.caption })
        assertEquals(listOf(GifCaptionTone.GOLD, GifCaptionTone.CYAN, GifCaptionTone.WHITE), together.map { it.tone })
        assertEquals(listOf(front, bar), parts[7].appearance?.layers?.map { it.caption })
        assertEquals(listOf(bar), parts[9].appearance?.layers?.map { it.caption })
        assertNull(parts[10].appearance)

        val behind = bar.copy(aboveCaption = false)
        val barBehind = GifCaptionSchedule(delays, GifTimedCaptions(listOf(behind, back, front)))
        assertEquals(listOf(behind, back, front), barBehind.partAt(12)?.appearance?.layers?.map { it.caption })
    }

    @Test fun captionLayersKeepTheirOwnRangeAndShareTheTwelveCueLimit() {
        val back = cue("Back", 0, 20)
        val front = cue("Front", 0, 20).copy(frontTextLayer = true)
        val text = (1..5).flatMap { index ->
            val start = index * 20L
            listOf(cue("Back ${index}", start, start + 20),
                cue("Front ${index}", start, start + 20).copy(frontTextLayer = true))
        }
        assertEquals(12, GifTimedCaptions(listOf(back, front) + text).items.size)
        assertThrows(IllegalArgumentException::class.java) {
            GifTimedCaptions(listOf(back, front, cue("Third", 10, 20)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GifTimedCaptions(listOf(back, front, cue("Third", 10, 20).copy(frontTextLayer = true)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GifTimedCaptions(listOf(back, front) + text + cue("Thirteenth", 120, 140))
        }
    }

    @Test fun adjacentFrameMoveKeepsOverlayEventsOutsideTheSwappedPeriods() {
        val original = listOf(100, 200, 100, 300)
        val moved = listOf(100, 100, 200, 300)
        val laterTitle = GifTimedCaptions(listOf(cue("Later title", 42, 60)))
        val originalLater = GifCaptionSchedule(original, laterTitle)
        val movedLater = GifCaptionSchedule(moved, laterTitle)
        assertTrue(originalLater.preservesAdjacentMove(1, movedLater))
        assertTrue(movedLater.preservesAdjacentMove(1, originalLater))
        assertFalse(originalLater.preservesAdjacentMove(0, movedLater))

        val onFirstMoved = GifTimedCaptions(listOf(cue("First moved", 10, 30)))
        assertFalse(GifCaptionSchedule(original, onFirstMoved)
            .preservesAdjacentMove(1, GifCaptionSchedule(moved, onFirstMoved)))
    }

    @Test fun barKeysHoldTheLastSizeAndCanRestoreCanonicalDefaults() {
        val baseSize = GifColorBarSize(34, 24)
        val larger = GifColorBarSize(60, 16)
        val resize = GifCaptionAppearanceKey(10, GifCaptionPlacement.TOP, GifCaptionTone.CYAN, larger)
        val move = GifCaptionAppearanceKey(20, GifCaptionPlacement.BOTTOM, GifCaptionTone.GOLD)
        val reset = GifCaptionAppearanceKey(30, GifCaptionPlacement.TOP, GifCaptionTone.CYAN,
            GifColorBarSize(GifColorBarSize.DEFAULT_WIDTH, GifColorBarSize.DEFAULT_HEIGHT))
        val bar = GifTimedCaption(UUID.randomUUID().toString(), "", 0, 40,
            appearanceKeys = GifCaptionAppearanceKeys(listOf(resize, move, reset)),
            kind = GifTimedOverlayKind.COLOR_BAR, colorBarSize = baseSize)
        val schedule = GifCaptionSchedule(listOf(100, 100, 100, 100), GifTimedCaptions(listOf(bar)))
        val parts = (0..3).map { schedule.periodParts(it).single() }
        assertEquals(listOf(10, 10, 10, 10), parts.map { it.delay })
        assertEquals(listOf(baseSize, larger, larger, null),
            parts.map { it.appearance?.layers?.single()?.colorBarSize })
        assertEquals(parts[1], schedule.partForKey(bar, resize))
        assertEquals(parts[2], schedule.partForKey(bar, move))
        assertEquals(parts[3], schedule.partForKey(bar, reset))
        assertThrows(IllegalArgumentException::class.java) {
            bar.copy(kind = GifTimedOverlayKind.TEXT, text = "Caption", colorBarSize = null)
        }
        assertThrows(IllegalArgumentException::class.java) { bar.copy(colorBarSize = reset.colorBarSize) }
    }

    private fun cue(text: String, start: Long, end: Long) = GifTimedCaption(UUID.randomUUID().toString(), text, start, end)
}
