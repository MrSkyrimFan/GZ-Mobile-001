package com.greenezone.gzphotoeditor.editor

import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProMaskCoverageTest {
    @Test fun projectiveCoverageMatchesIndependentPixelCentersAcrossTileBoundaries() {
        val source = ProProjectiveMap.projective(doubleArrayOf(.1, 0.0, .12, 0.0, .12, .15, .05, .02, 1.0))
            ?: error("Invalid reference projection")
        val center = ProMaskPoint(.40f, .36f)
        val radius = .16f
        val sampler = ProMaskCoverage(listOf(ProMaskStroke(listOf(center), radius, 0))).sampler(100, 100)
        fun tile(left: Int, width: Int) = ProMaskRegion(width, 6, .12, .15, .1, 0.0, 0.0, .12,
            columnOffset = left, projective = source)
        val whole = IntArray(48).also { sampler.write(tile(0, 8), it) }
        val left = IntArray(24).also { sampler.write(tile(0, 4), it) }
        val right = IntArray(24).also { sampler.write(tile(4, 4), it) }
        val expected = IntArray(48) { index ->
            val x = index % 8
            val y = index / 8
            val w = 1.0 + .05 * x + .02 * y
            val dx = (.1 * x + .12) / w - center.x
            val dy = (.12 * y + .15) / w - center.y
            if (dx * dx + dy * dy <= radius.toDouble() * radius) 0 else 255
        }
        assertTrue(0 in expected && 255 in expected)
        assertArrayEquals(expected, whole)
        for (row in 0 until 6) {
            assertArrayEquals(expected.copyOfRange(row * 8, row * 8 + 4), left.copyOfRange(row * 4, row * 4 + 4))
            assertArrayEquals(expected.copyOfRange(row * 8 + 4, row * 8 + 8), right.copyOfRange(row * 4, row * 4 + 4))
        }
    }

    private val center = ProMaskPoint(.5f, .5f)

    @Test fun emptyRecipeWritesNeutralCoverageOnlyInsideTheRequestedRegion() {
        val region = grid(3, 2)
        val output = IntArray(8) { -1 }
        ProMaskCoverage().sampler(400, 200).write(region, output)
        assertArrayEquals(intArrayOf(255, 255, 255, 255, 255, 255, -1, -1), output)
    }

    @Test fun hardBrushUsesTheShortEdgeAndAcceptsRotatedNonsquareSampling() {
        val mask = ProMaskCoverage(listOf(ProMaskStroke(listOf(center), .125f, 0)))
        // A 400x200 source gives a 25-pixel physical radius. Column steps
        // here move 25 source pixels down. The second row is 50 pixels right.
        val rotated = ProMaskRegion(3, 2, .5, .375, 0.0, .125, .125, 0.0)
        val actual = IntArray(rotated.size)
        mask.sampler(400, 200).write(rotated, actual)
        assertArrayEquals(intArrayOf(0, 0, 0, 255, 255, 255), actual)
    }

    @Test fun softCoreConcealsAndOrderedLaterStrokesRevealOrSetPartialCoverage() {
        val solidConceal = ProMaskStroke(listOf(center), .25f, 0)
        val softConceal = ProMaskStroke(listOf(center), .25f, 0, .5f)
        val softReveal = ProMaskStroke(listOf(center), .25f, 255, .5f)

        assertEquals(0, sample(softConceal, x = .625))
        assertEquals(128, sample(softConceal, x = .6875))
        assertEquals(255, sample(softConceal, x = .75))
        assertEquals(128, sample(solidConceal, softReveal, x = .6875))
        assertEquals(0, sample(softReveal, solidConceal, x = .6875))
        assertEquals(91, sample(solidConceal, ProMaskStroke(listOf(center), .25f, 91), x = .5))
    }

    @Test fun partialBrushBlendsOnceOntoAnExplicitStraightGrayscaleBase() {
        val region = ProMaskRegion(3, 1, .375, .5, .125, 0.0, 0.0, .125)
        val coverage = intArrayOf(64, 17, 128, -1)
        val brush = ProMaskStroke(listOf(center, center, center), .25f, 191, 0f)

        ProMaskCoverage(listOf(brush)).sampler(200, 200).apply(region, coverage)

        // Equal distance on each side gives 1/2 weight exactly once. The
        // repeated center points neither increase that weight nor replace the base.
        assertArrayEquals(intArrayOf(128, 191, 160, -1), coverage)
    }

    @Test fun strokeOpacityMixesCurrentCoverageTowardTheTargetOnceAfterSoftness() {
        val prior = ProMaskStroke(listOf(center), .25f, 80)
        val revealOnce = ProMaskStroke(listOf(center), .25f, 255, .5f, opacityPercent = 50)
        val repeatedEvents = ProMaskStroke(List(8) { center }, .25f, 255, .5f, opacityPercent = 50)
        val partial = ProMaskStroke(listOf(center), .25f, 128)
        assertEquals(168, sample(prior, revealOnce, x = .5))
        assertEquals(168, sample(prior, repeatedEvents, x = .5))
        assertEquals(212, sample(prior, revealOnce, revealOnce, x = .5))
        assertEquals(128, sample(prior, partial, x = .5))
        // 80 + (255 - 80) * 1/2 hardness falloff * 1/2 opacity, rounded once.
        assertEquals(124, sample(prior, revealOnce, x = .6875))
        assertEquals(255, sample(prior, revealOnce, x = .8125))
        assertThrows(IllegalArgumentException::class.java) {
            ProMaskStroke(listOf(center), .25f, 255, opacityPercent = 0)
        }
    }

    @Test fun collinearSubpointsAndRepeatedEventsDoNotIntensifyTheStroke() {
        val start = ProMaskPoint(.125f, .625f)
        val end = ProMaskPoint(.875f, .625f)
        val sparse = ProMaskStroke(listOf(start, end), .125f, 37, .25f)
        val dense = ProMaskStroke((0..24).flatMap { index ->
            val point = ProMaskPoint(.125f + index / 32f, .625f)
            listOf(point, point)
        }, .125f, 37, .25f)
        val region = grid(32, 26)
        val sparseOutput = IntArray(region.size)
        val denseOutput = IntArray(region.size)

        ProMaskCoverage(listOf(sparse)).sampler(600, 400).write(region, sparseOutput)
        ProMaskCoverage(listOf(dense)).sampler(600, 400).write(region, denseOutput)

        assertArrayEquals(sparseOutput, denseOutput)
        assertEquals(37, sparseOutput[19 * region.width + 16])
        assertEquals(255, sparseOutput.first())
    }

    @Test fun buildUpAccumulatesSourceDabsBeforeOpacityAndIncreasesThroughFullFlow() {
        val end = ProMaskPoint(.5625f, .5f)
        fun stroke(points: List<ProMaskPoint>, flow: Int?, opacity: Int = 100, pressure: List<Int>? = null) =
            ProMaskStroke(points, .125f, 0, opacityPercent = opacity, pressureSamples = pressure, flowPercent = flow)

        // A radius of 1/8 gives a pitch of 1/16. Both scheduled dabs cover the first center.
        assertEquals(128, sample(stroke(listOf(center), 50), x = .5))
        assertEquals(64, sample(stroke(listOf(center, end), 50), x = .5))
        assertEquals(191, sample(stroke(listOf(center), 50, opacity = 50), x = .5))
        assertEquals(159, sample(stroke(listOf(center, end), 50, opacity = 50), x = .5))
        assertEquals(128, sample(stroke(listOf(center, end), null, opacity = 50), x = .5))
        assertEquals(128, sample(stroke(listOf(center, center, center), 50), x = .5))
        assertEquals(64, sample(stroke(listOf(center, ProMaskPoint(.53125f, .5f), end), 50), x = .5))
        assertEquals(255, sample(stroke(listOf(center, end), 50), x = .9))

        val pressure = listOf(128, 128)
        val pen = (1..100).map { flow -> sample(stroke(listOf(center, end), flow, pressure = pressure), x = .5) }
        assertEquals(true, pen.zipWithNext().all { (earlier, later) -> earlier >= later })
        assertEquals(63, pen.last())
        assertEquals(127, sample(stroke(listOf(center, end), null, pressure = pressure), x = .5))
    }

    @Test fun reusableRegionsProduceTheSameSamplesAsOneAffineRegion() {
        val stroke = ProMaskStroke(listOf(
            ProMaskPoint(.25f, .25f), ProMaskPoint(.5f, .375f), ProMaskPoint(.625f, .625f)
        ), .1875f, 23, .25f)
        val sampler = ProMaskCoverage(listOf(stroke)).sampler(312, 205)
        val whole = ProMaskRegion(16, 20, .875, .125, 0.0, .03125, -.03125, 0.0)
        val first = whole.copy(height = 7)
        val second = whole.copy(height = 13, rowOffset = 7)
        val all = IntArray(whole.size)
        val prefix = IntArray(first.size)
        val suffix = IntArray(second.size)

        sampler.write(whole, all)
        sampler.write(first, prefix)
        sampler.write(second, suffix)

        assertArrayEquals(all, prefix + suffix)
    }

    @Test fun hardBrushBoundaryIsIdenticalForDifferentTilePartitions() {
        val sampler = ProMaskCoverage(listOf(
            ProMaskStroke(listOf(ProMaskPoint(.375f, .5f)), .125f, 0)
        )).sampler(91, 91)
        val step = 1.0 / 91
        val whole = ProMaskRegion(91, 91, .5 * step, .5 * step, step, 0.0, 0.0, step)
        val single = IntArray(whole.size)
        sampler.write(whole, single)
        // This canvas pixel center is exactly on the hard brush's right edge.
        assertEquals(0, single[45 * whole.width + 45])
        assertEquals(255, single[45 * whole.width + 46])

        val tiled = IntArray(whole.size) { -1 }
        for ((left, width) in listOf(0 to 35, 35 to 56)) {
            for ((top, height) in listOf(0 to 39, 39 to 52)) {
                val tile = whole.copy(width = width, height = height, columnOffset = left, rowOffset = top)
                val coverage = IntArray(tile.size)
                sampler.write(tile, coverage)
                for (row in 0 until height) {
                    coverage.copyInto(tiled, (top + row) * whole.width + left, row * width, (row + 1) * width)
                }
            }
        }

        assertArrayEquals(single, tiled)
    }

    @Test fun recipeOwnsSnapshotsOfInputLists() {
        val points = mutableListOf(center)
        val stroke = ProMaskStroke(points, .125f, 113)
        val strokes = mutableListOf(stroke)
        val recipe = ProMaskCoverage(strokes)

        points.clear()
        strokes.clear()

        assertEquals(listOf(center), recipe.strokes.single().points)
        assertEquals(ProMaskCoverage(listOf(ProMaskStroke(listOf(center), .125f, 113))), recipe)
        assertEquals(113, sample(recipe.strokes.single(), x = .5))
    }

    @Test fun malformedAndOversizeInputsAreRejectedWithoutDroppingSamples() {
        assertThrows(IllegalArgumentException::class.java) { ProMaskPoint(Float.NaN, .5f) }
        assertThrows(IllegalArgumentException::class.java) { ProMaskPoint(.5f, -1f) }
        assertThrows(IllegalArgumentException::class.java) { ProMaskStroke(emptyList(), .25f, 0) }
        assertThrows(IllegalArgumentException::class.java) { ProMaskStroke(listOf(center), 0f, 0) }
        assertThrows(IllegalArgumentException::class.java) { ProMaskStroke(listOf(center), Float.POSITIVE_INFINITY, 0) }
        assertThrows(IllegalArgumentException::class.java) { ProMaskStroke(listOf(center), .25f, 256) }
        assertThrows(IllegalArgumentException::class.java) { ProMaskStroke(listOf(center), .25f, 2, Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) {
            ProMaskStroke(List(ProMaskCoverage.MAX_POINTS_PER_STROKE + 1) { center }, .25f, 0)
        }
        val stroke = ProMaskStroke(listOf(center), .25f, 0)
        assertEquals(ProMaskCoverage.MAX_STROKES, ProMaskCoverage(List(ProMaskCoverage.MAX_STROKES) { stroke }).strokes.size)
        assertThrows(IllegalArgumentException::class.java) {
            ProMaskCoverage(List(ProMaskCoverage.MAX_STROKES + 1) { stroke })
        }
        val largest = ProMaskStroke(List(ProMaskCoverage.MAX_POINTS_PER_STROKE) { center }, .25f, 0)
        val full = ProMaskCoverage(List(ProMaskCoverage.MAX_POINTS / largest.points.size) { largest })
        assertEquals(ProMaskCoverage.MAX_POINTS, full.strokes.sumOf { it.points.size })
        assertThrows(IllegalArgumentException::class.java) { ProMaskCoverage(full.strokes + stroke) }
        assertThrows(IllegalArgumentException::class.java) { ProMaskCoverage().sampler(0, 100) }
        assertThrows(IllegalArgumentException::class.java) { grid(ProMaskRegion.MAX_PIXELS + 1, 1) }
        assertThrows(IllegalArgumentException::class.java) { grid(1, 1).copy(rowY = 0.0) }
        assertThrows(IllegalArgumentException::class.java) { grid(1, 1).copy(firstX = Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { grid(2, 1).copy(columnOffset = Int.MAX_VALUE) }
        assertThrows(IllegalArgumentException::class.java) { grid(1, 2).copy(rowOffset = Int.MAX_VALUE) }
        val sampler = ProMaskCoverage(listOf(stroke)).sampler(100, 100)
        assertThrows(IllegalArgumentException::class.java) { sampler.write(grid(2, 2), IntArray(3)) }
        assertThrows(IllegalArgumentException::class.java) { sampler.apply(grid(1, 1), intArrayOf(256)) }
    }

    @Test fun canceledPreparationAndRasterizationDoNotChangeTheRecipeOrPoisonReusableScratch() {
        val stroke = ProMaskStroke(listOf(center), .25f, 0)
        val recipe = ProMaskCoverage(listOf(stroke))
        val canceled = CancellationException("Mask coverage canceled")
        assertSame(canceled, assertThrows(CancellationException::class.java) {
            recipe.sampler(80, 80) { throw canceled }
        })

        val sampler = recipe.sampler(80, 80)
        val region = grid(32, 24)
        val actual = IntArray(region.size)
        var checks = 0
        assertSame(canceled, assertThrows(CancellationException::class.java) {
            sampler.write(region, actual) { if (++checks == 8) throw canceled }
        })
        assertEquals(listOf(stroke), recipe.strokes)

        sampler.write(region, actual)
        assertEquals(0, actual[15 * region.width + 15])
        assertEquals(255, actual.first())
    }

    private fun sample(vararg strokes: ProMaskStroke, x: Double): Int {
        val output = IntArray(1)
        ProMaskCoverage(strokes.toList()).sampler(200, 200).write(
            ProMaskRegion(1, 1, x, .5, .125, 0.0, 0.0, .125), output
        )
        return output.single()
    }

    private fun grid(width: Int, height: Int) =
        ProMaskRegion(width, height, .015625, .015625, .03125, 0.0, 0.0, .03125)
}
