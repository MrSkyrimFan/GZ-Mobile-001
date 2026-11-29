package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ProBackdropGradientTest {
    @Test
    fun preservesColorTowardATransparentEndpointAndCanonicalizesOnlyRasterZero() {
        val redToTransparentBlue = ProBackdropGradient(0xffff5555.toInt(), 0x000000ff, 90)
        assertEquals(0xffff5555.toInt(), redToTransparentBlue.sample(0, 4))
        assertEquals(0x80ff5555.toInt(), redToTransparentBlue.sample(2, 4))
        assertEquals(0x40ff5555, redToTransparentBlue.sample(3, 4))
        assertEquals(0, redToTransparentBlue.sample(4, 4))
        assertEquals(0x000000ff, redToTransparentBlue.endArgb)
    }

    @Test
    fun weightsTheTwoStraightColorsByTheirDifferentAlphas() {
        val gradient = ProBackdropGradient(0xffff0000.toInt(), 0x550000ff)
        assertEquals(0xaabf0040.toInt(), gradient.sample(1, 2))
        assertEquals(0x550000ff, gradient.sample(2, 2))
        assertThrows(IllegalArgumentException::class.java) { ProBackdropGradient(angleDegrees = 360) }
    }
}
