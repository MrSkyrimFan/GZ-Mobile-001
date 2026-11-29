package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test

class ProSavedColorRangesTest {
    private val size = ProPixelSize(6, 1)
    private val source = ProMaskSourceRef("4".repeat(64), 127L, size)
    private val rgb = intArrayOf(0xffff0000.toInt(), 0xff009400.toInt(), 0xff000000.toInt(),
        0xffff0000.toInt(), 0x00ff0000, 0xffff0000.toInt())
    private val pick = ProColorRangePick(0, 0, ProColorRangeOperation.ADD)
    private val luminance = ProColorRangeSettings(1, ProSampledSelectionMetric.LUMINANCE)
    private val color = luminance.copy(metric = ProSampledSelectionMetric.COLOR)

    private fun id(index: Int) = "ce9d78f0-ebef-4310-aefd-" + index.toString().padStart(12, '0')

    private fun photo(layer: Int = 1, placement: Int = 2) = ProLayer("content://example/photo",
        name = "Photo", sourceSize = size, sourcePlacement = ProSourcePlacement(id(placement), .5f, .5f, 1f),
        layerId = id(layer))

    private fun preview(settings: ProColorRangeSettings = luminance, picks: List<ProColorRangePick> = listOf(pick)) =
        ProColorRangeMask.build(size, rgb, settings, picks) {}

    @Test fun retainedRecipeRebuildsIndependentGlobalAndConnectedLuminanceOnTheSameOriginal() {
        val global = preview()
        val connected = preview(luminance.copy(mode = ProSampledSelectionMode.CONTIGUOUS))
        val green = preview(color)
        assertArrayEquals(byteArrayOf(0b101011), global.copyCoverage())
        assertArrayEquals(byteArrayOf(0b000011), connected.copyCoverage())
        assertArrayEquals(byteArrayOf(0b101001), green.copyCoverage())
        val retained = requireNotNull(ProSavedColorRanges().add(id(3), "Distant reds", photo(), source, global))
        val both = requireNotNull(retained.add(id(4), "Joined shades", photo(), source, connected))
        val recipes = both.ranges
        assertEquals(listOf("Distant reds", "Joined shades"), recipes.map { it.name })
        assertEquals(emptyList<ProColorRangePick>(), recipes[1].picks.drop(1))
        assertArrayEquals(byteArrayOf(0b101011), preview(recipes[0].settings, recipes[0].picks).copyCoverage())
        assertArrayEquals(byteArrayOf(0b000011), preview(recipes[1].settings, recipes[1].picks).copyCoverage())
        assertEquals(listOf(recipes[0]), retained.ranges)
    }

    @Test fun recallRequiresSameStableLayerPlacementAndVerifiedOriginalFields() {
        val range = requireNotNull(ProSavedColorRanges().add(id(3), "Original", photo(), source, preview()))
            .ranges.single()
        assertTrue(range.belongsTo(photo(), source))
        assertTrue(range.belongsTo(photo().copy(uri = "content://new/location", rotationDegrees = 90f), source))
        assertFalse(range.belongsTo(photo(layer = 4), source))
        assertFalse(range.belongsTo(photo(placement = 5), source))
        assertFalse(range.belongsTo(photo(), source.copy(sha256 = "5".repeat(64))))
        assertFalse(range.belongsTo(photo(), source.copy(bytes = source.bytes + 1)))
        assertFalse(range.belongsTo(photo(), source.copy(size = ProPixelSize(1, 6))))
        assertFalse(range.belongsTo(photo().copy(sourceSize = ProPixelSize(1, 6)), source))
        assertFalse(range.belongsTo(photo().copy(kind = ProLayerKind.SHAPE), source))
    }

    @Test fun rangeRecordsOwnPicksAndRejectEmptyReviewOrCaseEquivalentNameWithoutChanges() {
        val mutable = mutableListOf(pick, ProColorRangePick(3, 0, ProColorRangeOperation.INTERSECT))
        val record = ProSavedColorRange(id(3), "Shades", id(1), id(2), source, luminance, mutable)
        mutable.clear()
        assertEquals(listOf(ProColorRangeOperation.ADD, ProColorRangeOperation.INTERSECT),
            record.picks.map { it.operation })
        val channels = ProSavedColorRanges(listOf(record))
        assertNull(channels.add(id(4), " SHADES ", photo(), source, preview()))
        assertNull(channels.add(id(3), "Other", photo(), source, preview()))
        val empty = ProColorRangeMask(size, color, listOf(pick), byteArrayOf(0))
        assertNull(channels.add(id(4), "Empty", photo(), source, empty))
        val blankPlacement = photo().copy(sourcePlacement = ProSourcePlacement("   ", .5f, .5f, 1f))
        assertNull(channels.add(id(4), "Invalid owner", blankPlacement, source, preview()))
        assertNull(channels.remove(id(8)))
        assertEquals(listOf(record), channels.ranges)
    }

    @Test fun capsChannelCountAndRemovesOnlyTheReviewedStableEntry() {
        val reviewed = preview()
        var channels = ProSavedColorRanges()
        for (index in 1..ProSavedColorRanges.MAX_RANGES) {
            channels = requireNotNull(channels.add(id(10 + index), "Range $index", photo(), source, reviewed))
        }
        assertNull(channels.add(id(40), "Extra", photo(), source, reviewed))
        val chosen = channels.ranges[5]
        val next = requireNotNull(channels.remove(chosen.id))
        assertEquals(channels.ranges.filter { it !== chosen }, next.ranges)
        assertTrue(next.ranges[5] === channels.ranges[6])
        assertEquals(ProSavedColorRanges.MAX_RANGES, channels.ranges.size)
    }
}
