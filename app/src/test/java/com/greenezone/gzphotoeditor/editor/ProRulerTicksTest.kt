package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProRulerTicksTest {
    @Test
    fun pannedAndZoomedTicksUseNativePixelCoordinatesOnBothAxes() {
        fun labels(axis: List<ProRulerTick>) = axis.filter { it.major }.map { it.pixel to it.screen }

        val first = ProRulerTicks.visible(1600, -400.0, .5, 0f, 300f, 60f)
        assertEquals(listOf(800 to 0f, 1000 to 100f, 1200 to 200f, 1400 to 300f), labels(first))
        assertEquals(ProRulerTick(840, 20f, false), first[1])
        val zoomed = ProRulerTicks.visible(1600, -700.0, 1.0, 0f, 300f, 60f)
        assertEquals(listOf(700 to 0f, 800 to 100f, 900 to 200f, 1000 to 300f), labels(zoomed))
        val vertical = ProRulerTicks.visible(1800, 100.0, .125, 0f, 400f, 60f)
        assertEquals(listOf(0 to 100f, 500 to 162.5f, 1000 to 225f, 1500 to 287.5f), labels(vertical))
        assertEquals(ProRulerTick(1800, 325f, false), vertical.last())
    }

    @Test
    fun onePixelTicksAndBoundedDistantAxesStayInsideTheViewport() {
        val clipped = ProRulerTicks.visible(6, 22.0, 64.0, 53f, 250f, 48f)
        assertEquals(listOf(ProRulerTick(1, 86f, true), ProRulerTick(2, 150f, true),
            ProRulerTick(3, 214f, true)), clipped)
        assertTrue(ProRulerTicks.visible(1600, 40.0, 1.0, 0f, 39f, 60f).isEmpty())
        assertTrue(ProRulerTicks.visible(1600, 40.0, Double.NaN, 0f, 100f, 60f).isEmpty())
        assertTrue(ProRulerTicks.visible(1600, 40.0, 1.0, 100f, 100f, 60f).isEmpty())

        val huge = ProRulerTicks.visible(Int.MAX_VALUE, -220000f.toDouble(), .0003, 1f, 90000f, 1f)
        assertFalse(huge.isEmpty())
        assertTrue(huge.size <= 451)
        assertTrue(huge.all { it.pixel >= 0 && it.screen in 1f..90000f })
        assertTrue(huge.zipWithNext().all { (a, b) -> a.pixel < b.pixel && a.screen < b.screen })
    }
}
