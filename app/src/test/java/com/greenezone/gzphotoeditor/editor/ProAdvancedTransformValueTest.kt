package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test

class ProAdvancedTransformValueTest {
    @Test fun signedPercentTextChecksExactBoundariesBeforeDoubleRounding() {
        val scale = ProAdvancedTransformValue.SCALE_X
        assertEquals(.6253125, requireNotNull(scale.parsePercent("62.53125")), 0.0)
        assertEquals(.25, requireNotNull(scale.parsePercent("+25")), 0.0)
        assertEquals(4.0, requireNotNull(scale.parsePercent("400")), 0.0)
        assertNull(scale.parsePercent("24.999999999999999999"))
        assertNull(scale.parsePercent("400.000000000000000001"))
        assertNull(scale.parsePercent("62."))
        assertNull(scale.parsePercent("6e1"))
        assertNull(scale.parsePercent("1,234.5"))
        assertNull(scale.parsePercent("NaN"))
        assertNull(ProAdvancedTransformValue.SKEW_X.parsePercent("-"))
        assertNull(ProAdvancedTransformValue.PERSPECTIVE_X.parsePercent("-25.000000000000000001"))
        assertEquals(-.125, requireNotNull(ProAdvancedTransformValue.SKEW_X.parsePercent(" -12,5 ")), 0.0)
        assertEquals(.005, requireNotNull(ProAdvancedTransformValue.PIVOT_X.parsePercent(".5")), 0.0)
    }

    @Test fun scaledTextRoundTripsEachAxisAndUpdatesOnlyThatCoefficient() {
        val expected = ProPrecisionTransform(scaleX = .6253125, scaleY = 2.123456789012345,
            skewX = -.125, skewY = .0625, pivotX = .375, pivotY = .9, perspectiveX = -.03, perspectiveY = .08)
        var rebuilt = ProLayerPrecision.neutral
        for (axis in ProAdvancedTransformValue.entries) {
            val coefficient = requireNotNull(axis.parsePercent(axis.currentPercent(expected)))
            rebuilt = axis.update(rebuilt, coefficient)
        }
        assertEquals(expected, rebuilt)
        assertEquals("62.53125", ProAdvancedTransformValue.SCALE_X.currentPercent(expected))
        assertEquals(expected.copy(pivotY = .8), ProAdvancedTransformValue.PIVOT_Y.update(expected, .8))
        assertThrows(IllegalArgumentException::class.java) {
            ProAdvancedTransformValue.PIVOT_Y.update(expected, Double.NaN)
        }
    }
}
