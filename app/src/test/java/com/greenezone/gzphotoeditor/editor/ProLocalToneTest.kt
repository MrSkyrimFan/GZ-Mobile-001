package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test

class ProLocalToneTest {
    @Test fun knownLowStrengthAndFeatheredCoverageKeepStraightColorAndExactAlpha() {
        val original = gray(96, 128)
        assertEquals(gray(99, 128), localTonePixel(original, ProLocalToneKind.DODGE, 5, 255))
        assertEquals(gray(93, 128), localTonePixel(original, ProLocalToneKind.BURN, 5, 255))
        assertEquals(gray(104, 128), localTonePixel(original, ProLocalToneKind.DODGE, 25, 128))
        assertEquals(gray(88, 128), localTonePixel(original, ProLocalToneKind.BURN, 25, 128))
        assertEquals(original, localTonePixel(original, ProLocalToneKind.DODGE, 100, 0))
        assertEquals(0x00123456, localTonePixel(0x00123456, ProLocalToneKind.DODGE, 100, 255))
        assertEquals(gray(255, 64), localTonePixel(gray(255, 64), ProLocalToneKind.BURN, 100, 255))
        assertEquals(gray(0, 64), localTonePixel(gray(0, 64), ProLocalToneKind.DODGE, 100, 255))
    }

    @Test fun replayKeepsTheChosenStrokeOrder() {
        val original = gray(96, 255)
        val light = localTonePixel(original, ProLocalToneKind.DODGE, 75, 255)
        val dark = localTonePixel(original, ProLocalToneKind.BURN, 25, 255)
        assertEquals(gray(141, 255), light)
        assertEquals(gray(81, 255), dark)
        assertEquals(gray(125, 255), localTonePixel(light, ProLocalToneKind.BURN, 25, 255))
        assertEquals(gray(122, 255), localTonePixel(dark, ProLocalToneKind.DODGE, 75, 255))
    }

    private fun gray(channel: Int, alpha: Int): Int =
        (alpha shl 24) or (channel shl 16) or (channel shl 8) or channel
}
