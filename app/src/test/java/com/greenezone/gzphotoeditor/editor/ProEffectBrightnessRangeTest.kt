package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ProEffectBrightnessRangeTest {
    @Test fun inclusiveEndpointsAndSoftMarginsUseEncodedBrightness() {
        val range = ProEffectBrightnessRange(96, 160, 32)
        val samples = listOf(63, 64, 80, 95, 96, 128, 160, 161, 176, 191, 192, 255)
        assertEquals(listOf(0, 0, 128, 247, 255, 255, 255, 247, 128, 8, 0, 0),
            samples.map { range.coverage(gray(it)) })
        val hard = ProEffectBrightnessRange(50, 185)
        assertEquals(255, hard.coverage(0xffff0000.toInt()))
        assertEquals(255, hard.coverage(0xff00ff00.toInt()))
        assertEquals(0, hard.coverage(0xff0000ff.toInt()))
        assertEquals(0, hard.coverage(gray(49)))
        assertEquals(255, hard.coverage(gray(50)))
        assertEquals(255, hard.coverage(gray(185)))
        assertEquals(0, hard.coverage(gray(186)))
    }

    @Test fun equalBrightnessPixelsCanBeSeparatedByOneStraightColorChannel() {
        val red = 0xffc80000.toInt()
        val green = 0xff003c00.toInt()
        val luma = ProEffectBrightnessRange(40, 48)
        assertEquals(255, luma.coverage(red))
        assertEquals(255, luma.coverage(green))
        val redRange = ProEffectBrightnessRange(180, 220, softness = 20, channel = ProEffectRangeChannel.RED)
        assertEquals(255, redRange.coverage(red))
        assertEquals(0, redRange.coverage(green))
        assertEquals(128, redRange.coverage(0x40aa6411))
        val greenRange = ProEffectBrightnessRange(50, 80, channel = ProEffectRangeChannel.GREEN)
        assertEquals(0, greenRange.coverage(red))
        assertEquals(255, greenRange.coverage(green))
        val blueRange = ProEffectBrightnessRange(100, 110, channel = ProEffectRangeChannel.BLUE)
        assertEquals(255, blueRange.coverage(0xff3ca569.toInt()))
        assertEquals(0, blueRange.coverage(0xffc86900.toInt()))
    }

    @Test fun fullSpanAndInvalidOrderedWidthsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { ProEffectBrightnessRange(0, 255) }
        assertThrows(IllegalArgumentException::class.java) { ProEffectBrightnessRange(97, 97) }
        assertThrows(IllegalArgumentException::class.java) { ProEffectBrightnessRange(97, 128, 65) }
        assertThrows(IllegalArgumentException::class.java) { ProEffectBrightnessRange(-1, 128, 8) }
    }

    private fun gray(value: Int): Int = -0x1000000 or (value shl 16) or (value shl 8) or value
}
