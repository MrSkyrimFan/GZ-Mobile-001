package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI

class ProStylusTiltTest {
    @Test fun quantizedAndroidAnglesHaveAStableAxialHalfTurnAndRejectInvalidMetadata() {
        val halfPi = (PI / 2).toFloat()
        assertEquals(0xff80, ProStylusTilt.fromAndroid(halfPi, 0f))
        assertEquals(0xff00, ProStylusTilt.fromAndroid(halfPi, halfPi))
        assertEquals(0xff00, ProStylusTilt.fromAndroid(halfPi, -halfPi))
        assertEquals(0x8040, ProStylusTilt.fromAndroid((PI / 4).toFloat(), (-PI / 4).toFloat()))
        assertEquals(0, ProStylusTilt.fromAndroid(0f, halfPi))
        assertEquals(0, ProStylusTilt.fromAndroid(Float.NaN, halfPi))
        assertEquals(0, ProStylusTilt.fromAndroid(halfPi, Float.POSITIVE_INFINITY))
        assertEquals(0, ProStylusTilt.fromAndroid(halfPi, -4f))
        assertEquals(0, ProStylusTilt.fromAndroid(2f, 0f))
        assertFalse(ProStylusTilt.isValid(0x0001))
        assertFalse(ProStylusTilt.isValid(0x10000))
    }

    @Test fun shortestAxisAndNeutralPresenceChangeShapeWithoutChangingPressureOrDistance() {
        val points = listOf(BrushPoint(.25f, .5f), BrushPoint(.75f, .5f))
        val stroke = InkStroke(points, thickness = .10f)
        val settings = ProBrushSettings(pressure = true, spacing = .5f)
        val standard = ProBrushDynamics(settings, listOf(63, 224))
        val angled = standard.copy(tilts = listOf(0xfff8, 0xff08))
        val round = mutableListOf<List<Float>>()
        val tilted = mutableListOf<List<Float>>()
        val angles = mutableListOf<Float>()
        ProBrushStampPlan.visit(stroke, standard, 256, 160, {}) { x, y, r, a -> round += listOf(x, y, r, a) }
        ProBrushStampPlan.visitOriented(stroke, angled, 256, 160, {}) { x, y, r, a, angle, minor ->
            tilted += listOf(x, y, r, a)
            angles += angle
            assertEquals(.45f, minor, .000001f)
        }
        assertEquals(round, tilted)
        assertEquals(17, tilted.size)
        assertEquals(180f, angles[8], .001f)
        assertEquals(174.375f, angles.first(), .001f)
        assertEquals(5.625f, angles.last(), .001f)
        assertEquals(.725f, ProStylusTilt.minorScale(0, 0xff80, .5), .000001f)
        assertEquals(90f, ProStylusTilt.angleDegrees(0xff80, 0, .5), .000001f)
    }

    @Test fun samePositionUpdatesAndBoundedGeometryReductionKeepSamplesAligned() {
        val start = BrushPoint(0f, .5f)
        val middle = BrushPoint(.4f, .5f)
        val later = BrushPoint(.8f, .5f)
        val settings = ProBrushSettings(pressure = true)
        var stroke = InkStroke(listOf(start))
        var dynamics = ProBrushDynamics(settings, listOf(255))
        ProStrokeSampling.appendStyled(stroke, dynamics, middle, .5f, 1f, 0xff80).also {
            stroke = it.first
            dynamics = it.second
        }
        assertEquals(listOf(0, 0xff80), dynamics.tilts)
        ProStrokeSampling.appendStyled(stroke, dynamics, middle, .6f, 1f).also {
            stroke = it.first
            dynamics = it.second
        }
        assertEquals(listOf(start, middle), stroke.points)
        assertTrue(dynamics.tilts.isEmpty())
        assertEquals(listOf(255, 153), dynamics.pressures)

        val points = List(ProStrokeSampling.MAX_POINTS) { index ->
            BrushPoint(index * .001f, .5f)
        }
        stroke = InkStroke(points)
        dynamics = ProBrushDynamics(settings, List(points.size) { it and 255 },
            List(points.size) { 0xff00 or (it and 255) })
        val (next, record) = ProStrokeSampling.appendStyled(stroke, dynamics, later, .5f, 1f, 0xff40)
        assertEquals(ProStrokeSampling.MAX_POINTS, next.points.size)
        assertEquals(points[0], next.points.first())
        assertEquals(later, next.points.last())
        assertEquals(0xff40, record.tilts.last())
        assertEquals(128, record.pressures.last())
        for ((index, point) in next.points.dropLast(1).withIndex()) {
            val original = points.indexOf(point)
            assertTrue(original >= 0)
            assertEquals(dynamics.pressures[original], record.pressures[index])
            assertEquals(dynamics.tilts[original], record.tilts[index])
        }
        assertThrows(IllegalArgumentException::class.java) { dynamics.copy(tilts = listOf(0x0080)) }
        assertThrows(IllegalArgumentException::class.java) { dynamics.copy(tilts = List(points.size) { 0 }) }
    }
}
