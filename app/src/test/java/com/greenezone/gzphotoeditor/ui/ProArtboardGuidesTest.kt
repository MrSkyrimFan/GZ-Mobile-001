package com.greenezone.gzphotoeditor.ui

import org.junit.Assert.*
import org.junit.Test

class ProArtboardGuidesTest {
    private val third = 1f / 3f

    @Test fun acquireAndReleaseUseScreenDistanceAtEachViewportScale() {
        val original = .6f
        for (projectedWidth in listOf(200f, 400f, 960f)) {
            fun snap(offset: Float, previous: Float? = null): Float? =
                ProArtboardGuides.snapAxis(third + offset / projectedWidth, original, projectedWidth, previous, 8f, 12f)

            assertNull(snap(10f))
            assertEquals(third, snap(7f))
            assertEquals(third, snap(11f, third))
            assertNull(snap(13f, third))
            assertNull(snap(-10f))
            assertEquals(third, snap(-7f))
            assertEquals(third, snap(-11f, third))
            assertNull(snap(-13f, third))
        }
    }

    @Test fun stationaryAxisDoesNotJumpAndProjectionChoosesNearestGuide() {
        assertNull(ProArtboardGuides.snapAxis(.49f, .49f, 300f, null, 8f, 12f))
        assertNull(ProArtboardGuides.snapAxis(.494f, .49f, 300f, null, 8f, 12f))
        assertEquals(.5f, ProArtboardGuides.snapAxis(.494f, .61f, 300f, null, 8f, 12f))
        val secondThird = 2f / 3f
        assertEquals(secondThird, ProArtboardGuides.snapAxis(.65f, .48f, 300f, null, 8f, 12f))
        assertNull(ProArtboardGuides.snapAxis(1f, .48f, 300f, secondThird, 8f, 12f))
    }
}
