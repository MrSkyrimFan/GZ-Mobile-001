package com.greenezone.gzphotoeditor.editor

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class ProPolygonSelectionDraftTest {
    @Test
    fun concaveOutlineClosesInAuthoredOrderWithoutMutatingEitherDraft() {
        val points = listOf(p(.2, .2), p(.8, .2), p(.8, .45), p(.45, .45), p(.45, .8), p(.2, .8))
        val empty = ProPolygonSelectionDraft()
        val draft = points.fold(empty) { state, point -> requireNotNull(state.add(point)) }
        assertTrue(empty.vertices.isEmpty())
        assertEquals(points, requireNotNull(draft.close()).points)
        assertEquals(points.dropLast(1), draft.undo().vertices)
        assertEquals(points, draft.vertices)
        assertSame(empty, empty.undo())
        assertNull(draft.add(points.first()))
    }

    @Test
    fun crossingTouchingAndBacktrackingEdgesAreRejectedEvenWhenAreaIsNotZero() {
        fun outline(vararg points: ProSelectionPoint) =
            points.fold(ProPolygonSelectionDraft()) { draft, vertex -> requireNotNull(draft.add(vertex)) }
        val crossing = outline(p(.1, .1), p(.9, .9), p(.15, .8), p(.8, .2))
        assertNull(crossing.close())
        assertEquals(4, crossing.vertices.size)
        assertNotNull(crossing.undo().close())
        val touches = outline(p(.1, .1), p(.9, .1), p(.9, .9), p(.5, .1), p(.1, .9))
        assertNull(touches.close())
        val overlap = outline(p(.1, .1), p(.8, .1), p(.4, .1), p(.8, .9), p(.1, .9))
        assertNull(overlap.close())
        assertNull(outline(p(.2, .2), p(.4, .2), p(.8, .2)).close())
    }

    @Test
    fun publishedVertexCapRetainsEveryPointAndAllowsIntentionalUndo() {
        val max = ProPolygonSelectionDraft.MAX_VERTICES
        val draft = (0 until max).fold(ProPolygonSelectionDraft()) { state, index ->
            val radians = index * 2.0 * PI / max
            requireNotNull(state.add(p(.5 + .4 * cos(radians), .5 + .4 * sin(radians))))
        }
        assertEquals(max, requireNotNull(draft.close()).points.size)
        assertNull(draft.add(p(.5, .5)))
        assertEquals(max - 1, draft.undo().vertices.size)
        assertEquals(max, draft.vertices.size)
    }

    private fun p(x: Double, y: Double) = ProSelectionPoint(x, y)
}
