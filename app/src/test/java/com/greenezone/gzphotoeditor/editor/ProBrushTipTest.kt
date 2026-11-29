package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProBrushTipTest {
    @Test
    fun grainKeepsTheBrushFootprintWithStableDenseAndSparseCoverage() {
        assertEquals(0, ProBrushTipCoverage.alpha(ProBrushTip.GRAIN, 0, 0, 1f))
        assertEquals(255, ProBrushTipCoverage.alpha(ProBrushTip.SMOOTH, 48, 48, 1f))
        assertEquals(14, ProBrushTipCoverage.alpha(ProBrushTip.GRAIN, 48, 48, 1f))
        assertEquals(252, ProBrushTipCoverage.alpha(ProBrushTip.GRAIN, 49, 47, 1f))
        assertEquals(3, ProBrushTipCoverage.alpha(ProBrushTip.GRAIN, 35, 53, 1f))
        assertTrue(ProBrushTipCoverage.alpha(ProBrushTip.GRAIN, 49, 47, 0f) in 230..251)
    }

    @Test
    fun reportedFullPressureDiameterUsesTheArtboardShortEdgeAndStableLimits() {
        assertEquals(12.0, ProBrushStampPlan.fullPressureDiameter(.06f, 400, 200), 0.0001)
        assertEquals(12.0, ProBrushStampPlan.fullPressureDiameter(.06f, 200, 400), 0.0001)
        assertEquals(.3, ProBrushStampPlan.fullPressureDiameter(0f, 200, 400), 0.0001)
        assertEquals(32.0, ProBrushStampPlan.fullPressureDiameter(1f, 200, 400), 0.0001)
    }
}
