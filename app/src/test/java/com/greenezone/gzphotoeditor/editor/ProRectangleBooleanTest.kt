package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProRectangleBooleanTest {
    @Test fun offsetUnionKeepsConcaveCornersAndExactOverlap() {
        val lower = ProRectangleEdges(2.0, 2.0, 6.0, 6.0)
        val upper = ProRectangleEdges(4.0, 0.0, 8.0, 4.0)
        val union = ProRectangleBoolean.contours(lower, upper, ProRectangleBooleanOperation.UNION).single()
        assertEquals(setOf(point(4, 0), point(8, 0), point(8, 4), point(6, 4),
            point(6, 6), point(2, 6), point(2, 2), point(4, 2)), union.toSet())
        assertEquals(8, union.size)
        assertEquals(28.0, signedArea(union), 0.0)

        val intersection = ProRectangleBoolean.contours(lower, upper,
            ProRectangleBooleanOperation.INTERSECT).single()
        assertEquals(setOf(point(4, 2), point(6, 2), point(6, 4), point(4, 4)), intersection.toSet())
        assertEquals(4.0, signedArea(intersection), 0.0)
    }

    @Test fun subtractingContainedRectangleKeepsIndependentHoleWinding() {
        val lower = ProRectangleEdges(0.0, 0.0, 10.0, 10.0)
        val upper = ProRectangleEdges(2.0, 3.0, 7.0, 8.0)
        val result = ProRectangleBoolean.contours(lower, upper, ProRectangleBooleanOperation.SUBTRACT)
        assertEquals(listOf(-25.0, 100.0), result.map(::signedArea).sorted())
        val hole = result.single { signedArea(it) < 0.0 }
        assertEquals(setOf(point(2, 3), point(7, 3), point(7, 8), point(2, 8)), hole.toSet())
        assertTrue(ProRectangleBoolean.contours(lower, lower, ProRectangleBooleanOperation.SUBTRACT).isEmpty())
    }

    @Test fun cornerContactMakesTwoLoopsAndEdgeContactHasNoIntersectionArea() {
        val lower = ProRectangleEdges(0.0, 0.0, 2.0, 2.0)
        val corner = ProRectangleEdges(2.0, 2.0, 4.0, 4.0)
        val edge = ProRectangleEdges(2.0, 0.0, 4.0, 2.0)
        val union = ProRectangleBoolean.contours(lower, corner, ProRectangleBooleanOperation.UNION)
        assertEquals(listOf(4, 4), union.map { it.size })
        assertEquals(listOf(4.0, 4.0), union.map(::signedArea))
        assertEquals(setOf(point(2, 2)), union.first().toSet().intersect(union.last().toSet()))
        assertTrue(ProRectangleBoolean.contours(lower, corner, ProRectangleBooleanOperation.INTERSECT).isEmpty())
        assertTrue(ProRectangleBoolean.contours(lower, edge, ProRectangleBooleanOperation.INTERSECT).isEmpty())
        val joined = ProRectangleBoolean.contours(lower, edge, ProRectangleBooleanOperation.UNION).single()
        assertEquals(setOf(point(0, 0), point(4, 0), point(4, 2), point(0, 2)), joined.toSet())
    }

    private fun point(x: Int, y: Int) = ProGeometryPoint(x.toDouble(), y.toDouble())

    private fun signedArea(points: List<ProGeometryPoint>): Double = points.indices.sumOf { i ->
        val a = points[i]
        val b = points[(i + 1) % points.size]
        a.x * b.y - a.y * b.x
    } / 2.0
}
