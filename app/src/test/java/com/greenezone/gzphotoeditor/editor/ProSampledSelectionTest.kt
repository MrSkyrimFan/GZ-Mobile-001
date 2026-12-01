package com.greenezone.gzphotoeditor.editor

import com.greenezone.gzphotoeditor.editor.ProSampledSelectionMetric.COLOR
import com.greenezone.gzphotoeditor.editor.ProSampledSelectionMetric.LUMINANCE
import com.greenezone.gzphotoeditor.editor.ProSampledSelectionMode.CONTIGUOUS
import com.greenezone.gzphotoeditor.editor.ProSampledSelectionMode.GLOBAL
import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ProSampledSelectionTest {
    @Test fun colorUsesInclusiveStraightRgbRmsWithIndependentAlpha() {
        val domain = ProSampledSelectionDomain(6, 1, -5, 8)
        val seed = rgba(20, 40, 60, 80)
        val color = listOf(
            seed,
            rgba(30, 50, 70, 100),
            rgba(38, 40, 60, 100),
            rgba(37, 40, 60, 100),
            rgba(20, 40, 60, 0),
            rgba(20, 40, 60, 1)
        )
        // Three deltas of 10 and a single delta of 17 fit a tolerance of 10 RMS units.
        // Eighteen in a single channel has squared distance 324, above the limit of 300.
        val selection = build(domain, 100, seedAt(domain, seed), 10, COLOR, GLOBAL) { x, _ ->
            color[x - domain.columnOffset]
        }
        assertEquals(4, selection.selectedPixels)
        assertCoverage(intArrayOf(255, 255, 0, 255, 0, 255), selection, ProSelectionTile(6, 1, -5, 8))
    }

    @Test fun luminanceUsesExactLinearRec709AndMakesNoEarlyRounding() {
        val domain = ProSampledSelectionDomain(6, 1)
        val seed = rgba(200, 200, 200, 1000)
        val colors = listOf(
            seed,
            rgba(200, 200, 300, 1000),
            rgba(247, 200, 200, 1000),
            rgba(248, 200, 200, 1000),
            rgba(200, 214, 200, 1000),
            rgba(210, 210, 210, 1000)
        )
        // Deltas are exactly 0, 7.22, 9.9922, 10.2048, 10.0128, and 10 in this scale.
        val selection = build(domain, 1000, seedAt(domain, seed), 10, LUMINANCE, GLOBAL) { x, _ -> colors[x] }
        assertCoverage(intArrayOf(255, 255, 255, 0, 0, 255), selection, ProSelectionTile(6, 1))
    }

    @Test fun onlyTheSeedIslandConnectsAcrossEdgesAndTransparentCellsDoNotBridge() {
        val pattern = listOf("##t..#", "##t.#.", "..#...", "....##")
        val domain = ProSampledSelectionDomain(6, 4)
        val selected = rgba(1, 2, 3, 100)
        val transparent = rgba(1, 2, 3, 0)
        val other = rgba(70, 20, 60, 100)
        val source: (Int, Int) -> ProSampledSelectionSample = { x, y ->
            when (pattern[y][x]) {
                '#' -> selected
                't' -> transparent
                else -> other
            }
        }
        val local = build(domain, 100, seedAt(domain, selected), 0, COLOR, CONTIGUOUS, source = source)
        val global = build(domain, 100, seedAt(domain, selected), 0, COLOR, GLOBAL, source = source)
        assertEquals(4, local.selectedPixels)
        assertEquals(9, global.selectedPixels)
        assertCoverage(intArrayOf(
            255, 255, 0, 0, 0, 0,
            255, 255, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0
        ), local, ProSelectionTile(6, 4))
        assertCoverage(pattern.joinToString("").map { if (it == '#') 255 else 0 }.toIntArray(),
            global, ProSelectionTile(6, 4))
    }

    @Test fun bothMetricsAndModesMatchAnIndependentSignedTileOracle() {
        val domain = ProSampledSelectionDomain(23, 13, -6, -9)
        val output = ProSelectionTile(31, 21, -10, -12)
        val source: (Int, Int) -> ProSampledSelectionSample = { x, y ->
            val step = (x * x * 11 + y * 23 + 19) and 31
            rgba(94 + step, 146 - step, 110 + (step * 11 and 15), if ((x + y) % 7 == 0) 0 else 220)
        }
        val seed = ProSampledSelectionSeed(2, -5, source(2, -5))
        val tolerance = 13
        for (metric in ProSampledSelectionMetric.entries) for (mode in ProSampledSelectionMode.entries) {
            val selection = build(domain, 255, seed, tolerance, metric, mode, source = source)
            val expected = reference(domain, seed, tolerance, metric, mode, source)
            val full = ByteArray(output.size)
            selection.fill(output, full)
            val referencePixels = IntArray(output.size) { index ->
                val x = output.columnOffset + index % output.width
                val y = output.rowOffset + index / output.width
                if (domain.contains(x, y) && expected[(y - domain.rowOffset) * domain.width + x - domain.columnOffset])
                    255 else 0
            }
            assertCoverage(referencePixels, selection, output)
            val assembled = ByteArray(output.size)
            for ((top, height) in listOf(0 to 2, 2 to 7, 9 to 12)) {
                for ((left, width) in listOf(0 to 5, 5 to 1, 6 to 25)) {
                    val tile = ProSelectionTile(width, height, output.columnOffset + left, output.rowOffset + top)
                    val pixels = ByteArray(tile.size)
                    selection.fill(tile, pixels)
                    for (row in 0 until height) {
                        pixels.copyInto(assembled, (top + row) * output.width + left, row * width, (row + 1) * width)
                    }
                }
            }
            assertArrayEquals("$metric $mode tile seams", full, assembled)
            assertEquals(expected.count { it }, selection.selectedPixels)
        }
    }

    @Test fun contiguousSelectionCrossesTheActualPackedInputStripBoundaries() {
        val domain = ProSampledSelectionDomain(4_096, 9, -2048, 7)
        val sample = rgba(13, 17, 19, 255)
        val empty = rgba(0, 0, 0, 0)
        val seed = ProSampledSelectionSeed(domain.columnOffset + 1, domain.rowOffset, sample)
        val strips = mutableListOf<ProSelectionTile>()
        val selection = ProSampledSelection.build(domain, 255, seed, 0, COLOR, CONTIGUOUS) { tile, buffer ->
            strips += tile
            for (row in 0 until tile.height) for (column in 0 until tile.width) {
                val isLine = tile.columnOffset + column == domain.columnOffset + 1
                val separated = tile.columnOffset + column == domain.columnOffset + 3 && tile.rowOffset + row == 13
                buffer[row * tile.width + column] = (if (isLine || separated) sample else empty).packed()
            }
        }
        assertEquals(listOf(ProSelectionTile(4_096, 4, -2048, 7),
            ProSelectionTile(4_096, 4, -2048, 11), ProSelectionTile(4_096, 1, -2048, 15)), strips)
        assertEquals(9, selection.selectedPixels)
        assertCoverage(IntArray(30) { if (it % 5 == 1) 255 else 0 },
            selection, ProSelectionTile(5, 6, -2048, 10))
    }

    @Test fun colorRangeDomainKeepsNearFullConnectedAndGlobalCoverageAtThreeMegapixels() {
        val width = 2_000
        val height = 1_500
        val domain = ProSampledSelectionDomain(width, height, allowLargeColorRange = true)
        assertEquals(ProSampledSelection.MAX_COLOR_RANGE_PIXELS, domain.size)
        assertThrows(IllegalArgumentException::class.java) {
            ProSampledSelectionDomain(width, height + 1, allowLargeColorRange = true)
        }

        val seed = rgba(40, 40, 40, 255)
        val packed = seed.packed()
        val barrier = width - 2
        fun select(mode: ProSampledSelectionMode) = ProSampledSelection.build(
            domain, 255, seedAt(domain, seed), 0, LUMINANCE, mode
        ) { tile, pixels ->
            for (row in 0 until tile.height) {
                val start = row * tile.width
                pixels.fill(packed, start, start + tile.width)
                pixels[start + barrier] = 0L
            }
        }

        val right = ProSelectionTile(3, 2, width - 3, height - 2)
        val connected = select(CONTIGUOUS)
        assertEquals(barrier * height, connected.selectedPixels)
        assertCoverage(intArrayOf(255, 0, 0, 255, 0, 0), connected, right)

        val global = select(GLOBAL)
        assertEquals((width - 1) * height, global.selectedPixels)
        assertCoverage(intArrayOf(255, 0, 255, 255, 0, 255), global, right)
    }

    @Test fun unsignedScaleAndSignedCoordinateLimitsAreExact() {
        val max = ProSampledSelectionSample.MAX_SCALE
        val first = rgba(max, max, max, max)
        val last = rgba(0, 0, 0, max)
        val two = ProSampledSelectionDomain(2, 1)
        for (metric in ProSampledSelectionMetric.entries) {
            val short = build(two, max, seedAt(two, first), max - 1, metric, GLOBAL) { x, _ ->
                if (x == 0) first else last
            }
            val all = build(two, max, seedAt(two, first), max, metric, GLOBAL) { x, _ ->
                if (x == 0) first else last
            }
            assertCoverage(intArrayOf(255, 0), short, ProSelectionTile(2, 1))
            assertCoverage(intArrayOf(255, 255), all, ProSelectionTile(2, 1))
        }

        val edge = ProSampledSelectionDomain(2, 2, Int.MAX_VALUE - 1, Int.MIN_VALUE)
        val lastColumn = ProSampledSelectionSeed(Int.MAX_VALUE, Int.MIN_VALUE + 1, first)
        val selection = build(edge, max, lastColumn, 0, COLOR, CONTIGUOUS) { _, _ -> first }
        assertCoverage(intArrayOf(0, 255, 255, 0, 255, 255),
            selection, ProSelectionTile(3, 2, Int.MAX_VALUE - 2, Int.MIN_VALUE))
    }

    @Test fun staleTransparentOrOutOfRangeSeedsAndMalformedSourceSamplesAreRejected() {
        val domain = ProSampledSelectionDomain(3, 3)
        val sample = rgba(20, 30, 40, 100)
        val seed = seedAt(domain, sample)
        val neverRead: (ProSelectionTile, LongArray) -> Unit = { _, _ -> error("Must reject before reading") }
        assertThrows(IllegalArgumentException::class.java) {
            ProSampledSelection.build(domain, 100, seed.copy(column = -1), 0, COLOR, GLOBAL, read = neverRead)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProSampledSelection.build(domain, 100, seed.copy(sample = sample.copy(alpha = 0)), 0, COLOR, GLOBAL,
                read = neverRead)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProSampledSelection.build(domain, 100, seed, 101, COLOR, GLOBAL, read = neverRead)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProSampledSelection.build(domain, 65_536, seed, 0, COLOR, GLOBAL, read = neverRead)
        }
        assertThrows(IllegalArgumentException::class.java) {
            build(domain, 100, seed, 0, COLOR, GLOBAL) { _, _ -> sample.copy(alpha = 99) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            build(domain, 100, seed, 0, COLOR, GLOBAL) { x, y ->
                if (x == 2 && y == 2) rgba(101, 0, 0, 0) else sample
            }
        }
        assertEquals(ProSampledSelection.MAX_SOURCE_PIXELS, ProSampledSelectionDomain(1024, 1024).size)
        assertThrows(IllegalArgumentException::class.java) { ProSampledSelectionDomain(4_097, 1) }
        assertThrows(IllegalArgumentException::class.java) { ProSampledSelectionDomain(1024, 1025) }
        assertThrows(IllegalArgumentException::class.java) { ProSampledSelectionDomain(2, 1, Int.MAX_VALUE) }
    }

    @Test fun cancellationNeverPublishesPartialTopologyOrDestinationAndCanRetry() {
        val domain = ProSampledSelectionDomain(64, 16)
        val marked = rgba(30, 20, 10, 255)
        val empty = rgba(0, 0, 0, 0)
        val seed = seedAt(domain, marked)
        val input: (Int, Int) -> ProSampledSelectionSample = { x, _ -> if (x == 32) empty else marked }
        var result: ProSampledSelection? = null
        var read = false
        var checksAfterRead = 0
        assertThrows(Canceled::class.java) {
            result = ProSampledSelection.build(domain, 255, seed, 0, COLOR, CONTIGUOUS, checkActive = {
                if (read && ++checksAfterRead == domain.height + 3) throw Canceled()
            }) { tile, packed ->
                copyTile(tile, packed, input)
                read = true
            }
        }
        assertNull(result)

        val selection = build(domain, 255, seed, 0, COLOR, CONTIGUOUS, source = input)
        val tile = ProSelectionTile(64, 16)
        val output = ByteArray(tile.size + 3) { 93 }
        var checks = 0
        assertThrows(Canceled::class.java) { selection.fill(tile, output) { if (++checks == 3) throw Canceled() } }
        assertArrayEquals(ByteArray(output.size) { 93 }, output)
        selection.fill(tile, output)
        assertArrayEquals(ByteArray(tile.size) { if (it % 64 < 32) (-1).toByte() else 0.toByte() },
            output.copyOf(tile.size))
        assertArrayEquals(byteArrayOf(93, 93, 93), output.copyOfRange(tile.size, output.size))
    }

    private fun reference(
        domain: ProSampledSelectionDomain, seed: ProSampledSelectionSeed, tolerance: Int,
        metric: ProSampledSelectionMetric, mode: ProSampledSelectionMode,
        source: (Int, Int) -> ProSampledSelectionSample
    ): BooleanArray {
        fun luma(v: ProSampledSelectionSample) = .2126 * v.red + .7152 * v.green + .0722 * v.blue
        val wanted = seed.sample
        val matches = BooleanArray(domain.size) { index ->
            val pixel = source(domain.columnOffset + index % domain.width, domain.rowOffset + index / domain.width)
            val red = (pixel.red - wanted.red).toDouble()
            val green = (pixel.green - wanted.green).toDouble()
            val blue = (pixel.blue - wanted.blue).toDouble()
            val distance = if (metric == COLOR) sqrt((red * red + green * green + blue * blue) / 3)
                else abs(luma(pixel) - luma(wanted))
            pixel.alpha > 0 && distance <= tolerance + 1e-9
        }
        if (mode == GLOBAL) return matches
        val component = BooleanArray(domain.size)
        component[(seed.row - domain.rowOffset) * domain.width + seed.column - domain.columnOffset] = true
        // Independent fixed-point expansion visits the entire grid in passes, with no queue.
        do {
            val last = component.copyOf()
            for (index in component.indices) {
                if (!matches[index]) continue
                val x = index % domain.width
                component[index] = last[index] || x > 0 && last[index - 1] ||
                    x + 1 < domain.width && last[index + 1] ||
                    index >= domain.width && last[index - domain.width] ||
                    index < domain.size - domain.width && last[index + domain.width]
            }
        } while (!last.contentEquals(component))
        return component
    }

    private fun assertCoverage(expected: IntArray, result: ProSampledSelection, tile: ProSelectionTile) {
        val bytes = ByteArray(tile.size + 1) { 91 }
        result.fill(tile, bytes)
        assertArrayEquals(expected, IntArray(tile.size) { bytes[it].toInt() and 255 })
        assertEquals(91, bytes.last().toInt())
    }

    private fun build(
        domain: ProSampledSelectionDomain, scale: Int, seed: ProSampledSelectionSeed, tolerance: Int,
        metric: ProSampledSelectionMetric, mode: ProSampledSelectionMode,
        source: (Int, Int) -> ProSampledSelectionSample
    ): ProSampledSelection = ProSampledSelection.build(domain, scale, seed, tolerance, metric, mode) { tile, packed ->
        copyTile(tile, packed, source)
    }

    private fun copyTile(
        tile: ProSelectionTile, packed: LongArray, source: (Int, Int) -> ProSampledSelectionSample
    ) {
        for (y in 0 until tile.height) for (x in 0 until tile.width) {
            packed[y * tile.width + x] = source(tile.columnOffset + x, tile.rowOffset + y).packed()
        }
    }

    private fun seedAt(domain: ProSampledSelectionDomain, sample: ProSampledSelectionSample) =
        ProSampledSelectionSeed(domain.columnOffset, domain.rowOffset, sample)

    private fun rgba(r: Int, g: Int, b: Int, a: Int) = ProSampledSelectionSample(r, g, b, a)

    private class Canceled : RuntimeException()
}
