package com.greenezone.gzphotoeditor.editor

import com.greenezone.gzphotoeditor.editor.RegularPanoramaMerge.Bounds
import com.greenezone.gzphotoeditor.editor.RegularPanoramaMerge.Contribution
import com.greenezone.gzphotoeditor.editor.RegularPanoramaMerge.Footprint
import com.greenezone.gzphotoeditor.editor.RegularPanoramaMerge.Image
import com.greenezone.gzphotoeditor.editor.RegularPanoramaMerge.Pixels
import com.greenezone.gzphotoeditor.editor.RegularPanoramaMerge.SourceIdentity
import com.greenezone.gzphotoeditor.editor.RegularPanoramaMerge.Space
import com.greenezone.gzphotoeditor.editor.RegularPanoramaMerge.Transform
import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularPanoramaMergeTest {
    @Test fun measuresNegativeWorldBoundsAndFeathersAlphaWeightedOverlap() {
        val a = image('a', 4, 3, translate(-2.0, -1.0)) { _, _ -> red }
        val b = image('b', 4, 3, translate(0.0, -1.0)) { _, _ -> Pixel(0f, 0f, 1f, .5f) }
        val result = render(listOf(b, a), feather = 2.0)
        assertEquals(Bounds(-2, -1, 6, 3), result.summary.lineage.bounds)
        val measured = result.summary.lineage.contributions
        assertEquals(listOf(a.contribution, b.contribution), measured.map { it.input })
        assertEquals(Footprint(-2.0, -1.0, 2.0, 2.0), measured[0].footprint)
        assertEquals(Footprint(0.0, -1.0, 4.0, 2.0), measured[1].footprint)
        assertEquals(6, result.summary.overlapPixels)
        assertEquals(0, result.summary.uncoveredPixels)
        assertEquals(12, result.summary.contributingPixels(0))
        assertEquals(12, result.summary.contributingPixels(1))
        assertPixel(result, 0, 1, 0, 1, red)
        // Center scanline edge distances are 1.5 and .5, then .5 and 1.5.
        // The blue sample has half coverage in both pixels.
        assertPixel(result, 2, 1, 0, 2, Pixel(6f / 7f, 0f, 1f / 7f, 1f))
        assertPixel(result, 3, 1, 1, 2, Pixel(.4f, 0f, .6f, 1f))
        assertPixel(result, 5, 1, 1, 1, Pixel(0f, 0f, 1f, .5f))

        val emphasized = b.copy(contribution = b.contribution.copy(strength = 2.0))
        assertPixel(render(listOf(a, emphasized), feather = 2.0),
            2, 1, 0, 2, Pixel(.75f, 0f, .25f, 1f))
    }

    @Test fun alphaAwareBilinearKeepsHiddenColorOutOfTheStraightResult() {
        val a = image('a', 2, 2, translate(.5, .5)) { x, y ->
            when (y * 2 + x) {
                0 -> red
                1 -> Pixel(0f, 10f, 0f, 0f)
                2 -> Pixel(0f, 0f, 1f, .5f)
                else -> Pixel(-2f, .20f, 3f, 1f)
            }
        }
        val b = image('b', 1, 1, translate(4.0, 0.0)) { _, _ -> red }
        val result = render(listOf(a, b), feather = 0.0)
        assertEquals(Bounds(0, 0, 5, 3), result.summary.lineage.bounds)
        // Equal bilinear taps have total coverage 2.5 / 4. The transparent green
        // tap adds zero premultiplied color. Signed and above-white RGB survive.
        assertPixel(result, 1, 1, 0, 1, Pixel(-.4f, .08f, 1.4f, .625f))
        assertPixel(result, 0, 0, 0, 1, red)
        assertPixel(result, 2, 2, -1, 0, empty)
        assertPixel(result, 3, 0, -1, 0, empty)
        assertPixel(result, 4, 0, 1, 1, red)
    }

    @Test fun inverseProjectiveSamplingMatchesIndependentCoordinateOracle() {
        val projective = Transform(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, px = .25)
        val a = image('a', 3, 2, projective, space = Space.LINEAR_DISPLAY_P3) { x, y ->
            Pixel((x + .5f) / 5f, (y + .5f) / 5f, -.25f, 1f)
        }
        val b = image('b', 1, 1, translate(3.0, 0.0), space = Space.LINEAR_DISPLAY_P3) { _, _ -> red }
        val result = render(listOf(b, a), feather = 0.0)
        assertEquals(Bounds(0, 0, 4, 2), result.summary.lineage.bounds)
        assertEquals(Space.LINEAR_DISPLAY_P3, result.summary.lineage.space)
        val first = result.summary.lineage.contributions.first()
        assertEquals(projective, first.input.sourceToWorld)
        assertEquals(Footprint(0.0, 0.0, 12.0 / 7.0, 2.0), first.footprint)
        // The inverse of x'=x/(1+x/4), y'=y/(1+x/4) maps world
        // (.5,.5) to (4/7,4/7) and (1.5,.5) to (2.4,.8).
        assertPixel(result, 0, 0, 0, 1, Pixel(4f / 35f, 4f / 35f, -.25f, 1f))
        assertPixel(result, 1, 0, 0, 1, Pixel(.48f, .16f, -.25f, 1f))
        assertPixel(result, 1, 1, -1, 0, empty)
        assertPixel(result, 2, 0, -1, 0, empty)
        assertEquals(4, result.summary.uncoveredPixels)
        assertEquals(0, result.summary.overlapPixels)
    }

    @Test fun rotatedAffineCentersMapBackToTheirExactSourcePixels() {
        val rotate = Transform(0.0, -1.0, 2.0, 1.0, 0.0, 3.0)
        val a = image('a', 2, 3, rotate) { x, y ->
            Pixel((x + 1) / 8f, (y + 1) / 8f, -.5f, 1f)
        }
        val b = image('b', 1, 1, translate(2.0, 3.0)) { _, _ -> red }
        val result = render(listOf(b, a))
        assertEquals(Bounds(-1, 3, 4, 2), result.summary.lineage.bounds)
        assertPixel(result, 0, 0, 0, 1, Pixel(.125f, .375f, -.5f, 1f))
        assertPixel(result, 2, 1, 0, 1, Pixel(.25f, .125f, -.5f, 1f))
        assertPixel(result, 3, 0, 1, 1, red)
        assertPixel(result, 3, 1, -1, 0, empty)
    }

    @Test fun equalEffectiveWeightsUseTheSameSourceOrderAcrossInputPermutations() {
        val first = image('c', 2, 2) { _, _ -> red }
        val second = image('a', 2, 2) { _, _ -> Pixel(0f, 1f, 0f, 1f) }
        val a = render(listOf(first, second))
        val b = render(listOf(second, first))
        assertEquals(4, a.summary.overlapPixels)
        assertEquals(listOf(second.contribution.source, first.contribution.source),
            a.summary.lineage.contributions.map { it.input.source })
        for (y in 0..1) {
            assertArrayEquals(a.rows[y].rgba, b.rows[y].rgba, 0f)
            assertArrayEquals(a.rows[y].dominant, b.rows[y].dominant)
            assertArrayEquals(a.rows[y].count, b.rows[y].count)
            for (x in 0..1) assertPixel(a, x, y, 0, 2, Pixel(.5f, .5f, 0f, 1f))
        }
    }

    @Test fun aPairWithoutExclusivePixelCentersKeepsAutomaticBlending() {
        val first = image('a', 4, 3) { _, _ -> red }
        val second = image('b', 4, 3, translate(2.0, 0.0)) { _, _ -> Pixel(0f, 1f, 0f, 1f) }
        val third = image('c', 2, 3, translate(2.0, 0.0)) { _, _ -> Pixel(0f, 0f, 1f, 1f) }
        val fourth = image('d', 2, 3, translate(2.25, 0.0)) { _, _ -> Pixel(0f, 0f, 1f, 1f) }
        val seam = RegularPanoramaMerge.PairSeam(
            horizontal = true, laterSha256 = second.contribution.source.sha256, percent = 50,
            earlierSha256 = first.contribution.source.sha256
        )

        for (covering in listOf(third, fourth)) {
            val shots = listOf(first, second, covering)
            val invalid = assertThrows(IllegalArgumentException::class.java) {
                RegularPanoramaMerge.planWithSeams(shots, 0.0, listOf(seam))
            }
            assertEquals("These two shots have no overlap pixels without another shot.", invalid.message)
            assertPixel(render(shots, feather = 0.0), 2, 1, 0, 3, Pixel(1f / 3f, 1f / 3f, 1f / 3f, 1f))
        }
    }

    @Test fun preflightsSingularityHorizonLimitsAndMissingCoverage() {
        var reads = 0
        fun source(id: Char, transform: Transform = translate(0.0, 0.0)): Image =
            image(id, 2, 2, transform) { _, _ -> reads++; red }
        val first = source('a')
        val second = source('b')
        assertThrows(IllegalArgumentException::class.java) {
            RegularPanoramaMerge.plan(listOf(first, source('b', Transform(1.0, 2.0, 0.0, 1.0, 2.0, 0.0))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RegularPanoramaMerge.plan(listOf(first, source('b', Transform(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, px = -.5))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RegularPanoramaMerge.plan(listOf(first, source('b', translate(9_000.0, 0.0))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RegularPanoramaMerge.plan(listOf(first, source('b', translate(4_000.0, 4_000.0))))
        }
        assertThrows(IllegalArgumentException::class.java) { RegularPanoramaMerge.plan(listOf(first, first)) }
        assertThrows(IllegalArgumentException::class.java) { RegularPanoramaMerge.plan(listOf(first)) }
        assertThrows(IllegalArgumentException::class.java) {
            RegularPanoramaMerge.plan(listOf(first, second.copy(space = Space.LINEAR_DISPLAY_P3)))
        }
        assertThrows(IllegalArgumentException::class.java) { RegularPanoramaMerge.plan(listOf(first, second), Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { SourceIdentity("z".repeat(64), 1, 2, 2) }
        assertEquals(0, reads)

        val invisible = listOf(image('a', 1, 1) { _, _ -> empty }, image('b', 1, 1) { _, _ -> empty })
        val stagedRows = mutableListOf<Int>()
        val failure = assertThrows(IllegalArgumentException::class.java) {
            RegularPanoramaMerge.plan(invisible).compositeRows { y, rgba, dominant, count ->
                stagedRows += y
                assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), rgba, 0f)
                assertArrayEquals(intArrayOf(-1), dominant)
                assertArrayEquals(intArrayOf(0), count)
            }
        }
        assertEquals(listOf(0), stagedRows)
        assertTrue(failure.message.orEmpty().contains("visible coverage"))
    }

    @Test fun cancellationAndSourceFailuresLeaveOnlyStagedPrefixRows() {
        val a = image('a', 3, 4) { _, _ -> red }
        val normal = image('b', 3, 4) { _, _ -> Pixel(0f, 0f, 1f, 1f) }
        var cancel = false
        val cancelled = normal.copy(pixels = Pixels { x, y, rgba, check ->
            if (y == 1) cancel = true
            check()
            normal.pixels.read(x, y, rgba, check)
        })
        val staged = mutableListOf<Int>()
        assertThrows(CancellationException::class.java) {
            RegularPanoramaMerge.plan(listOf(a, cancelled))
                .compositeRows(checkActive = { if (cancel) throw CancellationException("Fixture canceled") }) {
                    y, _, _, _ -> staged += y
                }
        }
        assertEquals(listOf(0), staged)

        val unavailable = normal.copy(pixels = Pixels { x, y, rgba, check ->
            if (y == 1) throw IOException("Verified source became unavailable")
            normal.pixels.read(x, y, rgba, check)
        })
        staged.clear()
        val error = assertThrows(IOException::class.java) {
            RegularPanoramaMerge.plan(listOf(a, unavailable)).compositeRows { y, _, _, _ -> staged += y }
        }
        assertEquals("Verified source became unavailable", error.message)
        assertEquals(listOf(0), staged)

        val incomplete = normal.copy(pixels = Pixels { _, _, rgba, _ -> rgba[0] = 1f })
        assertThrows(IllegalArgumentException::class.java) { render(listOf(a, incomplete)) }
    }

    private data class Pixel(val red: Float, val green: Float, val blue: Float, val alpha: Float)
    private data class Row(val rgba: FloatArray, val dominant: IntArray, val count: IntArray)
    private data class Result(val rows: List<Row>, val summary: RegularPanoramaMerge.Summary)

    private val red = Pixel(1f, 0f, 0f, 1f)
    private val empty = Pixel(0f, 0f, 0f, 0f)

    private fun translate(x: Double, y: Double) = Transform(1.0, 0.0, x, 0.0, 1.0, y)

    private fun image(
        id: Char,
        width: Int,
        height: Int,
        transform: Transform = translate(0.0, 0.0),
        space: Space = Space.LINEAR_SRGB,
        pixel: (x: Int, y: Int) -> Pixel
    ): Image = Image(Contribution(SourceIdentity(id.toString().repeat(64), 500, width, height), transform), space) {
            x, y, rgba, _ ->
        require(x in 0 until width && y in 0 until height)
        val value = pixel(x, y)
        rgba[0] = value.red
        rgba[1] = value.green
        rgba[2] = value.blue
        rgba[3] = value.alpha
    }

    private fun render(images: List<Image>, feather: Double = 32.0): Result {
        val rows = mutableListOf<Row>()
        val summary = RegularPanoramaMerge.plan(images, feather).compositeRows { y, rgba, dominant, count ->
            assertEquals(rows.size, y)
            rows += Row(rgba.copyOf(), dominant.copyOf(), count.copyOf())
        }
        return Result(rows, summary)
    }

    private fun assertPixel(result: Result, x: Int, y: Int, source: Int, count: Int, expected: Pixel) {
        val row = result.rows[y]
        assertEquals(source, row.dominant[x])
        assertEquals(count, row.count[x])
        assertArrayEquals(floatArrayOf(expected.red, expected.green, expected.blue, expected.alpha),
            row.rgba.copyOfRange(x * 4, x * 4 + 4), .000001f)
    }
}
