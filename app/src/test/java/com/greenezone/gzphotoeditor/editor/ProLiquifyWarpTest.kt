package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test

class ProLiquifyWarpTest {
    private val size = ProPixelSize(160, 80)
    private val source = ProMaskSourceRef("1".repeat(64), 512L, size)

    @Test fun pushMovesTheSourceBackwardAtTheTargetAndAnchorsFarPixelsAndBorders() {
        val warp = ProLiquifyWarp.create(record(listOf(point(.35f, .5f), point(.60f, .5f))))
        val changed = sample(warp, .55, .5)
        assertTrue(changed[0] < .51)
        assertEquals(.5, changed[1], .00001)
        assertArrayEquals(doubleArrayOf(.85, .75), sample(warp, .85, .75), 0.0)
        assertArrayEquals(doubleArrayOf(0.0, .5), sample(warp, 0.0, .5), 0.0)
        assertArrayEquals(doubleArrayOf(1.0, .5), sample(warp, 1.0, .5), 0.0)
    }

    @Test fun intermediatePointerEventsDoNotIntensifyTheSameStraightDrag() {
        val start = point(.35f, .5f)
        val end = point(.60f, .5f)
        val sparse = ProLiquifyWarp.create(record(listOf(start, end)))
        val dense = ProLiquifyWarp.create(record(listOf(start, point(.36f, .5f), point(.41f, .5f),
            point(.48f, .5f), point(.53f, .5f), point(.58f, .5f), end)))
        for (column in 0..20) for (row in 0..12) {
            val x = column / 20.0
            val y = row / 12.0
            assertArrayEquals(sample(sparse, x, y), sample(dense, x, y), .000001)
        }
    }

    @Test fun repeatedLongDragsCannotExceedTheRecordedMeshBudget() {
        val points = List(64) { index -> point(if (index % 2 == 0) 0f else 1f, .5f) }
        val failure = runCatching { record(points) }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertFalse(ProLiquifyRecord.supportsSize(ProPixelSize(1000, 10)))
    }

    private fun sample(warp: ProLiquifyWarp, x: Double, y: Double): DoubleArray =
        DoubleArray(2).also { warp.map(x, y, it) }

    private fun record(points: List<ProMaskPoint>) = ProLiquifyRecord(
        "64000000-0000-4000-8000-000000000001", "verified-placement", source,
        listOf(ProLiquifyStroke("64000000-0000-4000-8000-000000000002", .14f, 100, points))
    )

    private fun point(x: Float, y: Float) = ProMaskPoint(x, y)
}
