package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProCubicPathTest {
    private val first = ProCubicNode(id(10), ProGeometryPoint(0.0, 0.0),
        incoming = ProGeometryPoint(-.2, .4), outgoing = ProGeometryPoint(0.0, 1.0))
    private val last = ProCubicNode(id(11), ProGeometryPoint(1.0, 0.0),
        incoming = ProGeometryPoint(1.0, 1.0), outgoing = ProGeometryPoint(1.2, .4))
    private val style = ProVectorStyle(fillArgb = 0x608040c0,
        stroke = ProVectorStroke(0xa0ff3333.toInt(), 6.5, ProVectorCap.ROUND, ProVectorJoin.BEVEL,
            dash = ProVectorDash(listOf(8.0, 12.0), 7.0)))

    @Test
    fun authoredCubicControlsAndExplicitClosingSegmentProduceKnownCoordinates() {
        val open = path()
        val contour = open.contours.single()
        assertEquals(1, contour.segments.size)
        val curve = contour.segments.single()
        assertEquals(ProGeometryPoint(0.0, 0.0), curve.pointAt(0.0))
        assertEquals(ProGeometryPoint(.15625, .5625), curve.pointAt(.25))
        assertEquals(ProGeometryPoint(.5, .75), curve.pointAt(.5))
        assertEquals(ProGeometryPoint(1.0, 0.0), curve.pointAt(1.0))

        val closed = checkNotNull(open.setClosed(contour.id, true))
        assertEquals(2, closed.contours.single().segments.size)
        val closing = closed.contours.single().segments.last()
        assertEquals(last.anchor, closing.start)
        assertEquals(last.outgoing, closing.firstControl)
        assertEquals(first.incoming, closing.secondControl)
        assertEquals(first.anchor, closing.end)
        assertEquals(.3, closing.pointAt(.5).y, 1e-9)
        assertEquals(open, closed.setClosed(contour.id, false))
    }

    @Test
    fun exactLayerPathContourAndNodeIdsOwnHandleAndTopologyEdits() {
        val original = path()
        val target = ProCubicNodeTarget(original.layerId, original.id, original.contours.single().id, last.id)
        val replacement = last.copy(incoming = ProGeometryPoint(.6, .4))
        val adjusted = checkNotNull(original.moveHandle(target, ProCubicHandle.INCOMING, replacement.incoming))
        assertEquals(listOf(first, replacement), adjusted.contours.single().nodes)
        assertEquals(listOf(first, last), original.contours.single().nodes)
        assertEquals(original.style, adjusted.style)
        assertEquals(original.id, adjusted.id)
        assertEquals(original.layerId, adjusted.layerId)
        assertSame(adjusted, adjusted.replaceNode(target, replacement))
        assertNotEquals(original.contours.single().segments.single().pointAt(.5),
            adjusted.contours.single().segments.single().pointAt(.5))

        val inserted = ProCubicNode(id(12), ProGeometryPoint(.8, .2))
        val amended = checkNotNull(adjusted.insertAfter(target, inserted))
        assertEquals(listOf(first.id, last.id, inserted.id), amended.contours.single().nodes.map { it.id })
        assertEquals(adjusted, amended.removeNode(target.copy(nodeId = inserted.id)))
        assertNull(adjusted.removeNode(target))
        assertNull(adjusted.replaceNode(target, inserted))
        assertNull(adjusted.insertAfter(target, first))
        assertNull(adjusted.moveHandle(target.copy(layerId = id(99)), ProCubicHandle.OUTGOING, null))
        assertNull(adjusted.moveHandle(target.copy(pathId = id(99)), ProCubicHandle.OUTGOING, null))
        assertNull(adjusted.moveHandle(target.copy(contourId = id(99)), ProCubicHandle.OUTGOING, null))
        assertNull(adjusted.moveHandle(target.copy(nodeId = id(99)), ProCubicHandle.OUTGOING, null))
    }

    @Test
    fun mutableInputContainersAndDistinctStyleEditsLeavePriorSnapshotsIntact() {
        val nodes = mutableListOf(first, last)
        val records = mutableListOf(ProCubicContour(id(3), false, nodes))
        val intervals = mutableListOf(7.0, 3.0)
        val dash = ProVectorDash(intervals, 1.0)
        val current = ProCubicPath(id(1), id(2), ProPixelSize(120, 160), records,
            style.copy(stroke = checkNotNull(style.stroke).copy(dash = dash)))
        nodes.clear()
        records.clear()
        intervals[0] = 100.0
        assertEquals(listOf(first, last), current.contours.single().nodes)
        assertEquals(listOf(7.0, 3.0), dash.intervalsPx)
        val solid = checkNotNull(current.withStyle(ProVectorStyle(fillArgb = 0xff000000.toInt())))
        assertEquals(current.contours, solid.contours)
        assertEquals(current.referenceSize, solid.referenceSize)
        assertEquals(current.style.stroke?.dash, dash)
        assertNull(solid.style.stroke)
    }

    @Test
    fun rejectsNonfiniteConflictingOrOverbudgetPathGeometryAndStyles() {
        assertInvalid { ProCubicNode(id(11), ProGeometryPoint(Double.NaN, 0.0)) }
        assertInvalid { ProCubicNode(id(11), ProGeometryPoint(1.1, 0.0)) }
        assertInvalid { last.copy(incoming = ProGeometryPoint(2.001, 0.0)) }
        assertInvalid { ProCubicContour(id(3), false, listOf(first, first)) }
        assertInvalid { ProCubicContour(id(3), true, listOf(first)) }
        assertInvalid { ProCubicPath(id(1), id(1), ProPixelSize(32, 32), path().contours, style) }
        assertInvalid {
            val duplicateNode = ProCubicContour(id(4), false, listOf(first, last.copy(id = id(12))))
            ProCubicPath(id(1), id(2), ProPixelSize(32, 32), path().contours + duplicateNode, style)
        }
        assertInvalid { ProCubicPath(id(1), id(2), ProPixelSize(16_385, 8), path().contours, style) }
        assertInvalid { ProVectorStroke(0, Double.POSITIVE_INFINITY) }
        assertInvalid { ProVectorStroke(0, 24.0, miterLimit = .5) }
        assertInvalid { ProVectorDash(listOf(1.0, 2.0, 3.0)) }
        assertInvalid { ProVectorDash(listOf(0.0, 2.0)) }
        assertInvalid { ProVectorDash(listOf(1.0, 2.0), 3.0) }
        assertInvalid { path().withStyle(style)?.contours?.single()?.segments?.single()?.pointAt(-1.0) }
    }

    @Test
    fun boundedDashEstimateDeclinesHugeFrequencyAndLengthBeforeRasterization() {
        val long = ProCubicContour(id(4), false, listOf(
            ProCubicNode(id(20), ProGeometryPoint(0.0, .5)),
            ProCubicNode(id(21), ProGeometryPoint(1.0, .5))
        ))
        val wide = ProCubicPath(id(1), id(2), ProPixelSize(8192, 2048), listOf(long), ProVectorStyle())
        assertEquals(8192.0, wide.controlLengthPx, 0.0)
        val ordinary = ProVectorStyle(stroke = ProVectorStroke(0xff000000.toInt(), 4.0,
            dash = ProVectorDash(listOf(2.0, 2.0))))
        assertTrue(wide.withStyle(ordinary) != null)
        val excessive = ordinary.copy(stroke = checkNotNull(ordinary.stroke).copy(
            dash = ProVectorDash(listOf(.25, .25))))
        assertNull(wide.withStyle(excessive))
        assertNull(wide.style.stroke)
        val winding = ProCubicContour(id(4), false, List(40) { index ->
            ProCubicNode(id(100 + index), ProGeometryPoint((index % 2).toDouble(), .5))
        })
        assertInvalid { ProCubicPath(id(1), id(2), ProPixelSize(8192, 2048), listOf(winding), ProVectorStyle()) }
    }

    private fun path() = ProCubicPath(id(1), id(2), ProPixelSize(64, 96),
        listOf(ProCubicContour(id(3), false, listOf(first, last))), style)

    private fun id(value: Int) = "78000000-0000-4000-8000-" + value.toString().padStart(12, '0')

    private fun assertInvalid(action: () -> Unit) {
        try {
            action()
            fail("Expected invalid vector data")
        } catch (_: IllegalArgumentException) {
            return
        }
    }
}
