package com.greenezone.gzphotoeditor.editor

import com.greenezone.gzphotoeditor.editor.ProSelectionCombine.ADD
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine.INTERSECT
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine.REPLACE
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine.SUBTRACT
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProCompoundSelectionTest {
    private val square = ProSelectionShape.Rectangle(0.0, 0.0, 1.0, 1.0)
    private val left = ProSelectionShape.Rectangle(0.0, 0.0, .5, 1.0)
    private val right = ProSelectionShape.Rectangle(.5, 0.0, 1.0, 1.0)

    @Test fun combinesGeometryBeforeAveragingItsOwnEdges() {
        assertEquals(128, pixel(REPLACE to left))
        assertEquals(128, pixel(REPLACE to left, ADD to left))
        assertEquals(128, pixel(REPLACE to left, INTERSECT to left))
        assertEquals(0, pixel(REPLACE to left, SUBTRACT to left))
        assertEquals(255, pixel(REPLACE to left, ADD to right))
        assertEquals(0, pixel(REPLACE to left, INTERSECT to right))
        assertEquals(128, pixel(REPLACE to square, SUBTRACT to right))
        assertEquals(128, pixel(REPLACE to square, SUBTRACT to left, REPLACE to left))
        assertEquals(64, pixel(REPLACE to left,
            INTERSECT to ProSelectionShape.Rectangle(.25, 0.0, .75, 1.0)))
    }

    @Test fun savedOperandKeepsItsWholeBooleanRecipeAtSubpixelResolution() {
        val middle = ProSelectionShape.Rectangle(.25, 0.0, .75, 1.0)
        val active = recipe(REPLACE to middle)
        val saved = recipe(REPLACE to square, SUBTRACT to middle)
        val combined = listOf(ADD to 255, SUBTRACT to 128, INTERSECT to 0)
        for ((mode, alpha) in combined) {
            val result = requireNotNull(active.combineSaved(saved, mode))
            assertEquals(2, result.operations.size)
            assertEquals(4, result.participatingOperations)
            assertEquals(saved, (result.operations.last().shape as ProSelectionShape.Group).selection)
            val sampler = result.sampler(ProSelectionProjection.canvas(1, 1))
            assertEquals(alpha, raster(sampler, ProSelectionTile(1, 1)).single().toInt() and 255)
            assertNull(active.combineSaved(result, mode))
        }
        val one = recipe(REPLACE to left)
        assertEquals(left, requireNotNull(active.combineSaved(one, ADD)).operations.last().shape)
        val full = ProCompoundSelection(List(ProCompoundSelection.MAX_OPERATIONS - 2) {
            ProSelectionOperation(ADD, left)
        })
        assertNull(full.combineSaved(saved, ADD))
    }

    @Test fun refinedSavedChannelsCombineExactFractionalCoverageInOrder() {
        val size = ProPixelSize(64, 64)
        val feather = ProAuthoredSelectionRefinement(size, ProAuthoredSelectionStep.FEATHER, 1)
        val active = ProCompoundSelection(recipe(REPLACE to left).operations, feather)
        val saved = ProCompoundSelection(recipe(REPLACE to right).operations, feather)
        val projection = ProSelectionProjection.canvas(64, 64)
        fun boundary(selection: ProCompoundSelection): List<Int> {
            val tile = ProSelectionTile(2, 1, 31, 32)
            val output = ByteArray(tile.size)
            selection.coverageSampler(projection)(tile, output) {}
            return output.map { it.toInt() and 255 }
        }

        // A radius-one tent gives complementary [191, 64] and [64, 191] on this seam.
        assertEquals(listOf(191, 64), boundary(active))
        assertEquals(listOf(64, 191), boundary(saved))
        val add = requireNotNull(active.combineSaved(saved, ADD))
        val subtract = requireNotNull(active.combineSaved(saved, SUBTRACT))
        val intersect = requireNotNull(active.combineSaved(saved, INTERSECT))
        assertEquals(listOf(191, 191), boundary(add))
        assertEquals(listOf(127, 0), boundary(subtract))
        assertEquals(listOf(64, 64), boundary(intersect))
        assertEquals(3, subtract.participatingOperations)
        assertEquals(active, subtract.undoStep())

        val second = requireNotNull(subtract.combineSaved(saved, ADD))
        assertEquals(listOf(127, 191), boundary(second))
        assertEquals(subtract, second.undoStep())
        val nested = requireNotNull(active.combineSaved(second, SUBTRACT))
        assertEquals(2, nested.coverageDepth)
        assertEquals(7, nested.participatingOperations)
        assertEquals(listOf(64, 0), boundary(nested))
        assertNull(active.combineSaved(nested, ADD))
        val inverse = ProCompoundSelection(active.operations + ProSelectionOperation.invertArtboard(afterRefinement = true),
            feather)
        assertEquals(listOf(64, 191), boundary(requireNotNull(inverse.combineSaved(saved, INTERSECT))))

        var bounded = active
        repeat(ProCompoundSelection.MAX_COVERAGE_STEPS) {
            bounded = requireNotNull(bounded.combineSaved(saved, ADD))
        }
        assertNull(bounded.combineSaved(saved, ADD))
        assertNull(bounded.invertStep())
        val full = ProCompoundSelection(List(ProCompoundSelection.MAX_OPERATIONS - 1) {
            ProSelectionOperation(ADD, left)
        })
        assertNull(full.combineSaved(saved, ADD))
    }

    @Test fun postCoverageInvertComplementsAnIndependentAffineArtboardBound() {
        val active = recipe(REPLACE to ProSelectionShape.Rectangle(.25, .25, .75, .75))
        val feather = ProAuthoredSelectionRefinement(ProPixelSize(64, 64), ProAuthoredSelectionStep.FEATHER, 1)
        val saved = ProCompoundSelection(recipe(REPLACE to left).operations, feather)
        val joined = requireNotNull(active.combineSaved(saved, ADD))
        val inverted = requireNotNull(joined.invertStep())
        assertEquals(joined, inverted.undoStep())
        assertTrue(inverted.hasExtendedCoverage)
        val tile = ProSelectionTile(8, 7, -1, -1)
        val projection = ProSelectionProjection(.25, .25, 4.0, 0.0, 2.0, 4.0)
        fun projected(selection: ProCompoundSelection) = ByteArray(tile.size).also {
            selection.coverageSampler(projection)(tile, it) {}
        }
        fun u(x: Double, y: Double): Double = (x - .25 - (y - .25) / 2.0) / 4.0
        fun v(y: Double): Double = (y - .25) / 4.0
        fun inside(x: Double, y: Double): Boolean = x >= 0.0 && x < 1.0 && y >= 0.0 && y < 1.0
        fun nativeFeather(x: Int, y: Int): Int {
            if (x !in 0 until 64 || y !in 0 until 64) return 0
            var weight = 0
            for (dy in -1..1) for (dx in -1..1) {
                if (x + dx in 0..31 && y + dy in 0..63) weight += (2 - kotlin.math.abs(dx)) * (2 - kotlin.math.abs(dy))
            }
            return (weight * 255 + 8) / 16
        }
        fun refinedAt(u: Double, v: Double): Int {
            val px = u * 64 - .5
            val py = v * 64 - .5
            val x = kotlin.math.floor(px).toInt()
            val y = kotlin.math.floor(py).toInt()
            val dx = px - x
            val dy = py - y
            val a = nativeFeather(x, y)
            val b = nativeFeather(x + 1, y)
            val c = nativeFeather(x, y + 1)
            val d = nativeFeather(x + 1, y + 1)
            val weighted = (a * (1.0 - dx) + b * dx) * (1.0 - dy) +
                (c * (1.0 - dx) + d * dx) * dy
            return kotlin.math.floor(weighted + .5).toInt()
        }

        val oldOutput = projected(joined)
        val inverse = projected(inverted)
        val expectedDomain = ByteArray(tile.size)
        for (row in 0 until tile.height) for (column in 0 until tile.width) {
            val x = tile.columnOffset + column
            val y = tile.rowOffset + row
            val index = row * tile.width + column
            var inArtboard = 0
            var geometricSamples = 0
            var refinedSamples = 0
            for (dy in 0..7) for (dx in 0..7) {
                val sy = y + (dy + .5) / 8
                val sampleU = u(x + (dx + .5) / 8, sy)
                val sampleV = v(sy)
                if (inside(sampleU, sampleV)) {
                    inArtboard++
                    refinedSamples += refinedAt(sampleU, sampleV)
                }
                if (sampleU >= .25 && sampleU < .75 && sampleV >= .25 && sampleV < .75) geometricSamples++
            }
            val domain = (inArtboard * 255 + 32) / 64
            expectedDomain[index] = domain.toByte()
            val geometric = (geometricSamples * 255 + 32) / 64
            val midpointU = u(x + .5, y + .5)
            val midpointV = v(y + .5)
            val center = if (inside(midpointU, midpointV)) refinedAt(midpointU, midpointV) else 0
            val boundedRefinement = if (domain == 255) center else (refinedSamples + 32) / 64
            assertEquals("Legacy projected alpha at ($x,$y)", maxOf(geometric, center), oldOutput[index].toInt() and 255)
            assertEquals("Inverted projected alpha at ($x,$y)", domain - maxOf(geometric, boundedRefinement),
                inverse[index].toInt() and 255)
        }
        val edge = tile.width + 1
        assertEquals(255, oldOutput[edge].toInt() and 255)
        assertEquals(6, inverse[edge].toInt() and 255)
        assertEquals(3, inverse[2 * tile.width + 1].toInt() and 255)
        assertEquals(4, inverse[4 * tile.width + 7].toInt() and 255)
        assertEquals(0, inverse[0].toInt() and 255)

        // Pixel (0,0) has 27 of 64 artboard samples. Full selection consumes all 108 alpha.
        val emptyRefined = ProCompoundSelection(recipe(SUBTRACT to square).operations, feather)
        val fullArtboard = requireNotNull(recipe(REPLACE to square).combineSaved(emptyRefined, ADD))
        assertEquals(108, projected(fullArtboard)[edge].toInt() and 255)
        assertArrayEquals(ByteArray(tile.size), projected(requireNotNull(fullArtboard.invertStep())))
        val emptyArtboard = requireNotNull(recipe(SUBTRACT to square).combineSaved(emptyRefined, ADD))
        assertArrayEquals(expectedDomain, projected(requireNotNull(emptyArtboard.invertStep())))

        val doubled = requireNotNull(inverted.invertStep())
        assertEquals(3, doubled.coverageSteps.size)
        assertEquals(inverted, doubled.undoStep())
        assertArrayEquals(oldOutput, projected(doubled))
        val intervening = requireNotNull(inverted.combineSaved(saved, ADD))
        assertEquals(6, projected(requireNotNull(intervening.invertStep()))[edge].toInt() and 255)
    }

    @Test fun featherAfterSoftCompositionUsesTheCombinedNativeCoverage() {
        val size = ProPixelSize(64, 64)
        val authored = ProAuthoredSelectionRefinement(size, ProAuthoredSelectionStep.FEATHER, 1)
        val a = ProCompoundSelection(recipe(REPLACE to left).operations, authored)
        val b = ProCompoundSelection(recipe(REPLACE to right).operations, authored)
        val combined = requireNotNull(a.combineSaved(b, SUBTRACT))
        val feathered = requireNotNull(combined.refineCoverage(authored))
        val inverted = requireNotNull(feathered.invertStep())
        val nested = requireNotNull(b.combineSaved(feathered, INTERSECT))
        assertEquals(authored, feathered.terminalCoverageRefinement)
        assertEquals(combined, feathered.undoStep())
        val edited = requireNotNull(feathered.refineCoverage(authored.copy(radiusPx = 2)))
        assertEquals(combined, edited.undoStep())
        assertEquals(2, edited.terminalCoverageRefinement?.radiusPx)
        assertNull(inverted.refineCoverage(authored))
        assertTrue(nested.hasCoverageRefinement)
        assertEquals(2, nested.coverageDepth)

        fun sample(selection: ProCompoundSelection, projection: ProSelectionProjection, tile: ProSelectionTile) =
            ByteArray(tile.size).also { selection.coverageSampler(projection)(tile, it) {} }
        fun tent(x: Int, y: Int, alpha: (Int, Int) -> Int): Int {
            if (x !in 0 until 64 || y !in 0 until 64) return 0
            var sum = 0
            for (dy in -1..1) for (dx in -1..1) {
                sum += (2 - kotlin.math.abs(dx)) * (2 - kotlin.math.abs(dy)) * alpha(x + dx, y + dy)
            }
            return (sum + 8) / 16
        }
        fun rightAt(x: Int, y: Int): Int =
            tent(x, y) { px, py -> if (px in 32..63 && py in 0..63) 255 else 0 }
        fun beforeAt(x: Int, y: Int): Int =
            (tent(x, y) { px, py -> if (px in 0..31 && py in 0..63) 255 else 0 } - rightAt(x, y))
                .coerceAtLeast(0)

        val projection = ProSelectionProjection.canvas(64, 64)
        val tile = ProSelectionTile(64, 64)
        val before = sample(combined, projection, tile)
        val after = sample(feathered, projection, tile)
        val inverse = sample(inverted, projection, tile)
        val nestedPixels = sample(nested, projection, tile)
        for (y in 0 until 64) for (x in 0 until 64) {
            val index = y * 64 + x
            val expected = tent(x, y, ::beforeAt)
            assertEquals("Original combination at ($x,$y)", beforeAt(x, y), before[index].toInt() and 255)
            assertEquals("Post-composition Feather at ($x,$y)", expected, after[index].toInt() and 255)
            assertEquals("Feather followed by Invert at ($x,$y)", 255 - expected, inverse[index].toInt() and 255)
            assertEquals("Nested Feather operand at ($x,$y)", minOf(rightAt(x, y), expected),
                nestedPixels[index].toInt() and 255)
        }
        assertEquals(listOf(255, 223, 127, 32, 0), (29..33).map { after[32 * 64 + it].toInt() and 255 })
        // Half a translated output pixel covers the first authored column. Its refined edge 159
        // contributes the rounded samples 89, 109, 129, 149, with four exterior samples at zero.
        val shifted = ProSelectionProjection(.5, 0.0, 64.0, 0.0, 0.0, 64.0)
        val boundary = ProSelectionTile(1, 1, 0, 32)
        assertEquals(96, sample(combined, shifted, boundary).single().toInt() and 255)
        assertEquals(60, sample(feathered, shifted, boundary).single().toInt() and 255)
    }

    @Test fun growsAndShrinksTheAlreadyCombinedNativeSoftCoverage() {
        val size = ProPixelSize(64, 64)
        val feather = ProAuthoredSelectionRefinement(size, ProAuthoredSelectionStep.FEATHER, 1)
        val leftCoverage = ProCompoundSelection(recipe(REPLACE to left).operations, feather)
        val rightCoverage = ProCompoundSelection(recipe(REPLACE to right).operations, feather)
        val combined = requireNotNull(leftCoverage.combineSaved(rightCoverage, SUBTRACT))
        val grow = feather.copy(step = ProAuthoredSelectionStep.GROW)
        val shrink = feather.copy(step = ProAuthoredSelectionStep.SHRINK)
        val grown = requireNotNull(combined.refineCoverage(grow))
        val shrunk = requireNotNull(combined.refineCoverage(shrink))
        assertEquals(grow, grown.terminalCoverageRefinement)
        assertEquals(shrink, shrunk.terminalCoverageRefinement)
        assertEquals(combined, grown.undoStep())
        assertEquals(combined, shrunk.undoStep())
        assertEquals(shrunk, grown.refineCoverage(shrink))
        assertTrue(grown.hasCoverageGrowShrink)
        assertTrue(shrunk.hasCoverageGrowShrink)

        fun authored(x: Int, y: Int, columns: IntRange): Int {
            if (x !in 0 until 64 || y !in 0 until 64) return 0
            var sum = 0
            for (dy in -1..1) for (dx in -1..1) {
                if (x + dx in columns && y + dy in 0..63) sum += (2 - kotlin.math.abs(dx)) * (2 - kotlin.math.abs(dy))
            }
            return (sum * 255 + 8) / 16
        }
        fun difference(x: Int, y: Int): Int =
            (authored(x, y, 0..31) - authored(x, y, 32..63)).coerceAtLeast(0)
        val projection = ProSelectionProjection.canvas(64, 64)
        val tile = ProSelectionTile(64, 64)
        fun sample(selection: ProCompoundSelection) = ByteArray(tile.size).also {
            selection.coverageSampler(projection)(tile, it) {}
        }
        val grownAlpha = sample(grown)
        val shrunkAlpha = sample(shrunk)
        for (y in 0 until 64) for (x in 0 until 64) {
            val cross = listOf(difference(x, y), difference(x - 1, y), difference(x + 1, y),
                difference(x, y - 1), difference(x, y + 1))
            val pixel = y * 64 + x
            assertEquals("Grow the composed alpha at ($x,$y)", cross.max(), grownAlpha[pixel].toInt() and 255)
            assertEquals("Shrink the composed alpha at ($x,$y)", cross.min(), shrunkAlpha[pixel].toInt() and 255)
        }
        assertEquals(127, grownAlpha[32 * 64 + 32].toInt() and 255)
        assertEquals(127, shrunkAlpha[32 * 64 + 30].toInt() and 255)
    }

    @Test fun emptyNegativeAndOutsideTilesHaveZeroCoverage() {
        assertEquals(0, pixel())
        assertEquals(0, pixel(SUBTRACT to square, INTERSECT to square))
        assertEquals(128, pixel(INTERSECT to right, SUBTRACT to right, ADD to left))
        assertEquals(128, pixel(ADD to left, SUBTRACT to right))
        val recipe = recipe(REPLACE to square)
        val sampler = recipe.sampler(ProSelectionProjection.canvas(12, 18))
        assertArrayEquals(ByteArray(36), raster(sampler, ProSelectionTile(6, 6, -6, 0)))
        assertArrayEquals(ByteArray(36), raster(sampler, ProSelectionTile(6, 6, 8, 18)))
        assertArrayEquals(byteArrayOf(0, 0, -1, -1),
            raster(sampler, ProSelectionTile(4, 1, -2, 0)))

        val zeroArea = ProSelectionShape.Lasso(listOf(point(.2, .2), point(.5, .5), point(.8, .8)))
        assertEquals(0, pixel(REPLACE to zeroArea))
    }

    @Test fun ellipseAndClosedLassoHaveDeterministicFractionalCoverage() {
        assertEquals(207, pixel(REPLACE to ProSelectionShape.Ellipse(0.0, 0.0, 1.0, 1.0)))
        val corner = ProSelectionShape.Lasso(listOf(point(0.0, 0.0), point(1.0, 0.0), point(0.0, 1.0)))
        // The strict diagonal contains 7 + 6 + ... + 1 of the 64 prescribed sample centers.
        assertEquals(112, pixel(REPLACE to corner))

        val contour = listOf(point(.25, .25), point(.75, .25), point(.75, .75), point(.25, .75), point(.25, .25))
        val repeatedWinding = ProSelectionShape.Lasso(contour + contour)
        assertEquals(64, pixel(REPLACE to repeatedWinding))
        val oppositeWinding = ProSelectionShape.Lasso(contour + contour.asReversed())
        assertEquals(0, pixel(REPLACE to oppositeWinding))
    }

    @Test fun subtractionKeepsTheHoleAndLaterAddCanRestoreOnePart() {
        val opening = ProSelectionShape.Rectangle(.25, .25, .75, .75)
        val restore = ProSelectionShape.Rectangle(.25, .25, .5, .5)
        val sampler = recipe(REPLACE to square, SUBTRACT to opening, ADD to restore)
            .sampler(ProSelectionProjection.canvas(4, 4))
        assertArrayEquals(byteArrayOf(
            -1, -1, -1, -1,
            -1, -1, 0, -1,
            -1, 0, 0, -1,
            -1, -1, -1, -1
        ), raster(sampler, ProSelectionTile(4, 4)))
    }

    @Test fun reflectedAndSkewedTilesMatchAnIndependentInverseSampleOracle() {
        val projection = ProSelectionProjection(-3.8, 7.1, 16.3, -3.2, -4.4, -11.9)
        val base = ProSelectionShape.Rectangle(.09, .13, .9, .87)
        val added = ProSelectionShape.Ellipse(.59, .10, .98, .64)
        val removed = ProSelectionShape.Lasso(listOf(point(.35, .43), point(.8, .46), point(.50, .81)))
        val clipped = ProSelectionShape.Ellipse(.05, .0, .95, .96)
        val sampler = recipe(REPLACE to base, ADD to added, SUBTRACT to removed, INTERSECT to clipped)
            .sampler(projection)
        val tile = ProSelectionTile(31, 23, -10, -10)
        val baseline = raster(sampler, tile)
        val inverse = inverseOracle(tile, projection, base, added, removed.points, clipped)
        assertArrayEquals(inverse, baseline)
        assertTrue(baseline.any { it.toInt() == -1 })
        assertTrue(baseline.any { it.toInt() != -1 && it.toInt() != 0 })

        val assembled = ByteArray(tile.size)
        for ((top, height) in listOf(0 to 4, 4 to 11, 15 to 8)) {
            for ((left, width) in listOf(0 to 3, 3 to 13, 16 to 15)) {
                val part = raster(sampler,
                    ProSelectionTile(width, height, tile.columnOffset + left, tile.rowOffset + top))
                for (row in 0 until height) {
                    part.copyInto(assembled, (top + row) * tile.width + left, row * width, (row + 1) * width)
                }
            }
        }
        assertArrayEquals("Tile seams preserve identical shared sample centers", baseline, assembled)
    }

    @Test fun wideIntervalsCrossWordsAndDoNotWritePastTheRequestedTile() {
        val width = ProSelectionTile.MAX_WIDTH
        val height = ProSelectionTile.MAX_PIXELS / width
        val sampler = recipe(REPLACE to ProSelectionShape.Rectangle(.25, 0.0, .75, 1.0),
            SUBTRACT to ProSelectionShape.Rectangle(.5, .25, .75, .75))
            .sampler(ProSelectionProjection.canvas(width, height))
        val tile = ProSelectionTile(width, height)
        val output = ByteArray(tile.size + 5) { 91 }
        sampler.fill(tile, output)
        for (y in 0 until height) for (x in 0 until width) {
            val selected = x in 1_024 until 3_072 && !(x >= 2_048 && y in 1..2)
            assertEquals(if (selected) 255 else 0, output[y * width + x].toInt() and 255)
        }
        assertArrayEquals(ByteArray(5) { 91 }, output.copyOfRange(tile.size, output.size))
    }

    @Test fun cancellationLeavesTheDestAndOutsideBytesUntouchedAndSamplerCanRetry() {
        val tile = ProSelectionTile(23, 17)
        val sampler = recipe(ADD to square).sampler(ProSelectionProjection.canvas(tile.width, tile.height))
        val dest = ByteArray(tile.size + 1) { 91 }
        var checks = 0
        assertThrows(Canceled::class.java) {
            sampler.fill(tile, dest) { if (++checks == 23) throw Canceled() }
        }
        assertArrayEquals(ByteArray(dest.size) { 91 }, dest)
        sampler.fill(tile, dest)
        assertArrayEquals(ByteArray(tile.size) { -1 }, dest.copyOf(tile.size))
        assertEquals(91, dest.last().toInt())
    }

    @Test fun recipeCopiesInputAndRejectsInvalidAndOversizedGeometryAndTiles() {
        val authored = mutableListOf(point(0.0, 0.0), point(1.0, 0.0), point(0.0, 1.0))
        val lasso = ProSelectionShape.Lasso(authored)
        val changes = mutableListOf(ProSelectionOperation(REPLACE, lasso))
        val selection = ProCompoundSelection(changes)
        authored.clear()
        changes.clear()
        assertEquals(3, lasso.points.size)
        assertEquals(listOf(ProSelectionOperation(REPLACE, lasso)), selection.operations)
        assertThrows(UnsupportedOperationException::class.java) { (lasso.points as MutableList<ProSelectionPoint>).clear() }
        assertThrows(UnsupportedOperationException::class.java) { (selection.operations as MutableList<ProSelectionOperation>).clear() }

        assertThrows(IllegalArgumentException::class.java) { point(-.01, .5) }
        assertThrows(IllegalArgumentException::class.java) { point(.5, Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { ProSelectionShape.Rectangle(.5, .2, .5, .7) }
        assertThrows(IllegalArgumentException::class.java) { ProSelectionShape.Ellipse(.1, .2, .9, Double.POSITIVE_INFINITY) }
        assertThrows(IllegalArgumentException::class.java) { ProSelectionShape.Lasso(List(2) { point(.1, .2) }) }
        assertThrows(IllegalArgumentException::class.java) {
            ProSelectionShape.Lasso(List(ProCompoundSelection.MAX_LASSO_POINTS + 1) { point(.1, .2) })
        }
        val operation = ProSelectionOperation(ADD, square)
        assertEquals(ProCompoundSelection.MAX_OPERATIONS,
            ProCompoundSelection(List(ProCompoundSelection.MAX_OPERATIONS) { operation }).operations.size)
        assertThrows(IllegalArgumentException::class.java) {
            ProCompoundSelection(List(ProCompoundSelection.MAX_OPERATIONS + 1) { operation })
        }
        val full = polygon(ProCompoundSelection.MAX_LASSO_POINTS)
        val largest = List(4) { full }
        val remainder = ProCompoundSelection.MAX_TOTAL_LASSO_POINTS - 4 * ProCompoundSelection.MAX_LASSO_POINTS
        assertEquals(5, ProCompoundSelection(largest + polygon(remainder)).operations.size)
        assertThrows(IllegalArgumentException::class.java) {
            ProCompoundSelection(largest + polygon(remainder + 1))
        }
        assertThrows(IllegalArgumentException::class.java) { ProSelectionTile(4_097, 1) }
        assertThrows(IllegalArgumentException::class.java) { ProSelectionTile(1, 129) }
        assertThrows(IllegalArgumentException::class.java) { ProSelectionTile(129, 128) }
        assertThrows(IllegalArgumentException::class.java) { ProSelectionTile(2, 1, Int.MAX_VALUE) }
        assertThrows(IllegalArgumentException::class.java) { ProSelectionProjection(0.0, 0.0, 1.0, 1.0, 2.0, 2.0) }
        assertThrows(IllegalArgumentException::class.java) {
            ProSelectionProjection(0.0, Double.POSITIVE_INFINITY, 1.0, 0.0, 0.0, 1.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            selection.sampler(ProSelectionProjection.canvas(2, 2)).fill(ProSelectionTile(2, 2), ByteArray(3))
        }
    }

    private fun inverseOracle(
        tile: ProSelectionTile,
        projection: ProSelectionProjection,
        base: ProSelectionShape.Rectangle,
        added: ProSelectionShape.Ellipse,
        triangle: List<ProSelectionPoint>,
        clipped: ProSelectionShape.Ellipse
    ): ByteArray {
        fun inEllipse(x: Double, y: Double, e: ProSelectionShape.Ellipse): Boolean {
            val u = (x * 2 - e.left - e.right) / (e.right - e.left)
            val v = (y * 2 - e.top - e.bottom) / (e.bottom - e.top)
            return u * u + v * v < 1
        }
        fun inTriangle(x: Double, y: Double): Boolean = triangle.indices.all { index ->
            val a = triangle[index]
            val b = triangle[(index + 1) % triangle.size]
            (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x) > 0
        }
        val determinant = projection.xAxisX * projection.yAxisY - projection.yAxisX * projection.xAxisY
        return ByteArray(tile.size) { index ->
            var selected = 0
            for (row in 0..7) for (column in 0..7) {
                val u = tile.columnOffset + index % tile.width + (2 * column + 1) / 16.0 - projection.originX
                val v = tile.rowOffset + index / tile.width + (2 * row + 1) / 16.0 - projection.originY
                val x = (u * projection.yAxisY - v * projection.yAxisX) / determinant
                val y = (v * projection.xAxisX - u * projection.xAxisY) / determinant
                val inBase = x >= base.left && x < base.right && y >= base.top && y < base.bottom
                if ((inBase || inEllipse(x, y, added)) && !inTriangle(x, y) && inEllipse(x, y, clipped))
                    selected++
            }
            ((selected * 255 + 32) / 64).toByte()
        }
    }

    private fun polygon(points: Int) = ProSelectionOperation(ADD, ProSelectionShape.Lasso(
        List(points) { point(.1 + (it % 3) * .1, .2 + (it % 2) * .1) }))

    private fun pixel(vararg steps: Pair<ProSelectionCombine, ProSelectionShape>): Int {
        val sampler = recipe(*steps).sampler(ProSelectionProjection.canvas(1, 1))
        return raster(sampler, ProSelectionTile(1, 1)).single().toInt() and 255
    }

    private fun recipe(vararg steps: Pair<ProSelectionCombine, ProSelectionShape>) =
        ProCompoundSelection(steps.map { ProSelectionOperation(it.first, it.second) })

    private fun raster(sampler: ProCompoundSelectionSampler, tile: ProSelectionTile): ByteArray =
        ByteArray(tile.size).also { sampler.fill(tile, it) }

    private fun point(x: Double, y: Double) = ProSelectionPoint(x, y)

    private class Canceled : RuntimeException()
}
