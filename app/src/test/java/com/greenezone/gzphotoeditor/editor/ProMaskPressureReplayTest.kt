package com.greenezone.gzphotoeditor.editor

import java.util.concurrent.CancellationException
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class ProMaskPressureReplayTest {
    private val extent = ProPixelSize(200, 100)

    private fun stroke(points: List<ProMaskPoint>, opacity: Int = 100, hardness: Float = 1f, radius: Float = .0625f) =
        ProMaskStroke(points, radius, 0, hardness, opacity)

    private fun maximum(replay: ProMaskPressureReplay, x: Double, y: Double): Double =
        replay.dabs.maxOf { dab ->
            val dx = x - dab.x
            val dy = y - dab.y
            replay.influence(dab, dx * dx + dy * dy)
        }

    @Test fun absentAndFullPressureUseTheExactContinuousMaskPath() {
        val ordinary = stroke(listOf(ProMaskPoint(.25f, .5f), ProMaskPoint(.75f, .5f)), opacity = 50)
        assertNull(ProMaskPressureReplay.prepare(ordinary, null, extent))
        assertNull(ProMaskPressureReplay.prepare(ordinary, intArrayOf(255, 255), extent))
        val values = IntArray(3)
        ProMaskCoverage(listOf(ordinary)).sampler(extent.width, extent.height)
            .write(ProMaskRegion(3, 1, .25, .5, .25, 0.0, 0.0, 1.0), values)
        assertArrayEquals(intArrayOf(128, 128, 128), values)
    }

    @Test fun knownPressuresAndOpacityUseMaximumWithinOneStrokeAndBlendOnce() {
        val left = ProMaskPoint(.1875f, .5f)
        val right = ProMaskPoint(.8125f, .5f)
        val low = requireNotNull(ProMaskPressureReplay.prepare(stroke(listOf(left)), intArrayOf(64), extent))
        val high = requireNotNull(ProMaskPressureReplay.prepare(stroke(listOf(right)), intArrayOf(192), extent))
        val half = requireNotNull(ProMaskPressureReplay.prepare(stroke(listOf(left), opacity = 50),
            intArrayOf(64), extent))
        fun pull(old: Int, fraction: Double) = (old * (1.0 - fraction)).roundToInt()
        val lowAtCenter = maximum(low, .375, .5)
        assertEquals(191, pull(255, lowAtCenter))
        assertEquals(143, pull(191, lowAtCenter))
        assertEquals(63, pull(255, maximum(high, 1.625, .5)))
        assertEquals(223, pull(255, maximum(half, .375, .5)))

        val overlapping = requireNotNull(ProMaskPressureReplay.prepare(
            stroke(listOf(left, ProMaskPoint(.21875f, .5f))), intArrayOf(64, 64), extent))
        assertTrue(overlapping.dabs.size > 2)
        assertEquals(191, pull(255, maximum(overlapping, .40625, .5)))
        assertEquals(0.0, maximum(overlapping, .40625, .62), 0.0)
        val soft = requireNotNull(ProMaskPressureReplay.prepare(stroke(listOf(left), hardness = .5f),
            intArrayOf(64), extent))
        assertEquals(223, pull(255, maximum(soft, .375, .5 + .0625 * .75)))
    }

    @Test fun sourceDistanceResamplingMatchesCollinearPressureSamplesAndRetainsStationaryPressurePeak() {
        val a = ProMaskPoint(.125f, .375f)
        val midpoint = ProMaskPoint(.375f, .375f)
        val b = ProMaskPoint(.625f, .375f)
        val shortRecipe = requireNotNull(ProMaskPressureReplay.prepare(
            stroke(listOf(a, b)), intArrayOf(64, 192), extent))
        val detailedRecipe = requireNotNull(ProMaskPressureReplay.prepare(
            stroke(listOf(a, midpoint, b)), intArrayOf(64, 128, 192), extent))
        assertEquals(shortRecipe.dabs.size, detailedRecipe.dabs.size)
        assertEquals(33, shortRecipe.dabs.size)
        for ((short, detailed) in shortRecipe.dabs.zip(detailedRecipe.dabs)) {
            assertEquals(short.x, detailed.x, 1e-12)
            assertEquals(short.y, detailed.y, 1e-12)
            assertEquals(short.pressure, detailed.pressure, 1e-12)
        }
        assertEquals(128 / 255.0, detailedRecipe.dabs[16].pressure, 1e-12)
        assertEquals(.75, detailedRecipe.dabs[16].x, 1e-12)
        assertEquals(.375, detailedRecipe.dabs[16].y, 1e-12)
        val hold = requireNotNull(ProMaskPressureReplay.prepare(stroke(listOf(a, a, a, a)),
            intArrayOf(64, 192, 192, 100), extent))
        assertEquals(1, hold.dabs.size)
        assertEquals(192 / 255.0, hold.dabs.single().pressure, 1e-12)
    }

    @Test fun offGridInteriorPressurePeakSurvivesAShortPathAndDoesNotDuplicateAFullPitchedEndpoint() {
        val start = ProMaskPoint(.25f, .5f)
        val midpoint = ProMaskPoint(.2578125f, .5f)
        val end = ProMaskPoint(.265625f, .5f)
        val withHold = requireNotNull(ProMaskPressureReplay.prepare(stroke(listOf(start, midpoint, midpoint, end)),
            intArrayOf(0, 64, 255, 0), extent))
        assertEquals(listOf(ProMaskPressureDab(.5, .5, 0.0), ProMaskPressureDab(.515625, .5, 1.0),
            ProMaskPressureDab(.53125, .5, 0.0)), withHold.dabs)
        assertEquals(1.0, maximum(withHold, .515625, .5), 0.0)
        val withoutHold = requireNotNull(ProMaskPressureReplay.prepare(stroke(listOf(start, midpoint, end)),
            intArrayOf(0, 192, 0), extent))
        assertEquals(3, withoutHold.dabs.size)
        assertEquals(192 / 255.0, maximum(withoutHold, .515625, .5), 0.0)
    }

    @Test fun offAxisSpacingTerminalDabAndBoundedCancellationAreIndependentOfPixelDensity() {
        val a = ProMaskPoint(.25f, .25f)
        val b = ProMaskPoint(.359375f, .5f)
        val angled = stroke(listOf(a, b))
        val replay = requireNotNull(ProMaskPressureReplay.prepare(angled, intArrayOf(0, 255), extent))
        assertEquals(0.0, replay.dabs.first().pressure, 0.0)
        assertEquals(ProMaskPressureDab(.71875, .5, 1.0), replay.dabs.last())
        for ((left, right) in replay.dabs.dropLast(1).zipWithNext()) {
            assertEquals(.03125, kotlin.math.hypot(right.x - left.x, right.y - left.y), 1e-12)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProMaskPressureReplay.prepare(angled, intArrayOf(128), extent)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProMaskPressureReplay.prepare(angled, intArrayOf(0, 256), extent)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProMaskPressureReplay.prepare(stroke(listOf(a, b), radius = .000001f), intArrayOf(0, 255), extent)
        }
        val pressure = intArrayOf(0, 255)
        var checks = 0
        assertThrows(CancellationException::class.java) {
            ProMaskPressureReplay.prepare(angled, pressure, extent) {
                if (++checks == 8) throw CancellationException("pressure fixture cancellation")
            }
        }
        assertArrayEquals(intArrayOf(0, 255), pressure)
        assertEquals(listOf(a, b), angled.points)
    }
}
