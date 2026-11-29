package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test

class ProBrushDynamicsTest {
    @Test fun pressureAndSpacingRemainAttachedToTheDecimatedGeometry() {
        val first = BrushPoint(.1f, .2f)
        val last = BrushPoint(.9f, .7f)
        var ink = InkStroke(listOf(first), thickness = .03f)
        var style = ProBrushDynamics(ProBrushSettings(pressure = true), listOf(0))
        for (index in 1..600) {
            val t = index / 600f
            val sample = if (index == 600) last else BrushPoint(.1f + t * .8f, .2f + t * .5f)
            val next = ProStrokeSampling.appendStyled(ink, style, sample, t, 1f)
            ink = next.first
            style = next.second
        }
        assertEquals(ProStrokeSampling.MAX_POINTS, ink.points.size)
        assertEquals(0, style.pressures.first())
        assertEquals(255, style.pressures.last())
        assertEquals(first, ink.points.first())
        assertEquals(last, ink.points.last())
        for ((point, key) in ink.points.zip(style.pressures)) {
            val expected = ((point.x - .1f) / .8f * 255f)
            assertEquals(expected, key.toFloat(), .55f)
        }
        data class Stamp(val x: Float, val y: Float, val radius: Float, val flow: Float)
        fun plan(settings: ProBrushSettings) = buildList {
            ProBrushStampPlan.visit(ink, style.copy(settings = settings), 512, 320, { }) { x, y, r, f ->
                add(Stamp(x, y, r, f))
            }
        }
        val dense = plan(style.settings.copy(spacing = .12f))
        val sparse = plan(style.settings.copy(spacing = .90f, stabilization = .65f))
        assertTrue(dense.size > sparse.size * 4)
        assertEquals(first.x * 512, dense.first().x, .001f)
        assertEquals(last.y * 320, sparse.last().y, .001f)
        assertTrue(dense.first().radius * 4 < dense.last().radius)
        assertTrue(dense.first().flow < dense.last().flow)
        assertEquals(255, ProBrushDynamics.pressureByte(ProBrushSettings(), .04f))
    }
}
