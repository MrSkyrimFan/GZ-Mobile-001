package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test

class ProLiquifyRegionTest {
    private val size = ProPixelSize(211, 109)
    private val source = ProMaskSourceRef("5".repeat(64), 900L, size)
    private val area = ProLiquifyRegion(37, 23, 181, 91)

    @Test
    fun selectedCornersSnapToPhysicalSourceEdgesAndRequirePositiveUsefulSize() {
        val first = ProMaskPoint(37.2f / size.width, 23.1f / size.height)
        val opposite = ProMaskPoint(181.1f / size.width, 90.9f / size.height)
        assertEquals(area, ProLiquifyRegion.between(first, opposite, size))
        assertEquals(area, ProLiquifyRegion.between(opposite, first, size))
        assertNull(ProLiquifyRegion.between(first, first, size))
        assertNull(ProLiquifyRegion.between(first, ProMaskPoint(39f / size.width, opposite.y), size))
        assertFalse(ProLiquifyRegion(37, 23, 212, 91).fits(size))
        assertThrows(IllegalArgumentException::class.java) {
            ProLiquifyStroke(id(3), .18f, 100, listOf(first), ProLiquifyMode.FREEZE, area)
        }
        assertThrows(IllegalArgumentException::class.java) {
            record(stroke(3, .50f, ProLiquifyRegion(37, 23, 212, 91)))
        }
    }

    @Test
    fun heldRegionLeavesEveryOutsideCenterAndExistingFreezeUnchanged() {
        val priorStroke = stroke(3, .19f)
        val freeze = ProLiquifyStroke(id(4), .15f, 100,
            listOf(ProMaskPoint(.41f, .52f)), ProLiquifyMode.FREEZE)
        val constrained = stroke(5, .52f, area)
        val oldMesh = ProLiquifyWarp.create(record(priorStroke, freeze))
        val newMesh = ProLiquifyWarp.create(record(priorStroke, freeze, constrained))
        assertTrue(newMesh.lastStrokeChanged)
        val oldPoint = DoubleArray(2)
        val newPoint = DoubleArray(2)
        // The comparison lattice deliberately differs from both source sizes and the mesh spacing.
        var changedInside = 0
        for (y in 0 until 131) for (x in 0 until 263) {
            val nx = (x + .5) / 263
            val ny = (y + .5) / 131
            val px = nx * size.width
            val py = ny * size.height
            oldMesh.map(nx, ny, oldPoint)
            newMesh.map(nx, ny, newPoint)
            if (px < 37 || px >= 181 || py < 23 || py >= 91) {
                assertArrayEquals("outside at ${x},${y}", oldPoint, newPoint, 0.0)
            } else if (!oldPoint.contentEquals(newPoint)) {
                changedInside++
            }
        }
        assertTrue(changedInside > 200)
        oldMesh.map(.41, .52, oldPoint)
        newMesh.map(.41, .52, newPoint)
        assertEquals(1.0, newMesh.frozenCoverage(.41, .52), 0.0)
        assertArrayEquals(oldPoint, newPoint, 0.0)
        oldMesh.map(.72, .52, oldPoint)
        newMesh.map(.72, .52, newPoint)
        assertTrue(newPoint[0] < oldPoint[0] - .02)
        oldMesh.map(.65, .19, oldPoint)
        newMesh.map(.65, .19, newPoint)
        assertTrue(oldPoint[0] < .63)
        assertArrayEquals(oldPoint, newPoint, 0.0)
    }

    private fun stroke(number: Int, y: Float, region: ProLiquifyRegion? = null) =
        ProLiquifyStroke(id(number), .22f, 100, listOf(ProMaskPoint(.28f, y), ProMaskPoint(.79f, y)),
            ProLiquifyMode.PUSH, region)

    private fun record(vararg strokes: ProLiquifyStroke) =
        ProLiquifyRecord(id(1), id(2), source, strokes.toList())

    private fun id(number: Int) = "99200000-0000-4000-8000-" + number.toString().padStart(12, '0')
}
