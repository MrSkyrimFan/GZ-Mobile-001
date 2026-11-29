package com.greenezone.gzphotoeditor.editor

import com.greenezone.gzphotoeditor.editor.ProSelectionRefinementKind.FEATHER
import com.greenezone.gzphotoeditor.editor.ProSelectionRefinementKind.GROW
import com.greenezone.gzphotoeditor.editor.ProSelectionRefinementKind.SHRINK
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProSelectionRefinementTest {
    @Test fun growAndShrinkUseExactCircularExtremaAndPreserveIntermediateCoverage() {
        val bounds = ProSelectionBounds(9, 9)
        val tile = ProSelectionTile(9, 9)
        val grown = refine(GROW, 2, tile, bounds) { x, y ->
            if (x == 4 && y == 4) 209 else 0
        }
        for (y in 0..8) for (x in 0..8) {
            val distanceSquared = (x - 4) * (x - 4) + (y - 4) * (y - 4)
            assertEquals(if (distanceSquared <= 4) 209 else 0, grown[y * 9 + x].unsigned())
        }

        val shrunk = refine(SHRINK, 2, tile, bounds) { x, y ->
            if (x == 4 && y == 4) 97 else 207
        }
        for (y in 0..8) for (x in 0..8) {
            val distanceSquared = (x - 4) * (x - 4) + (y - 4) * (y - 4)
            val expected = when {
                x !in 2..6 || y !in 2..6 -> 0
                distanceSquared <= 4 -> 97
                else -> 207
            }
            assertEquals(expected, shrunk[y * 9 + x].unsigned())
        }
    }

    @Test fun featherUsesTheExactSeparableWeightsAndRoundsOnlyOnce() {
        val bounds = ProSelectionBounds(1, 1)
        val tile = ProSelectionTile(5, 5, -2, -2)
        assertArrayEquals(byteArrayOf(
            0, 0, 0, 0, 0,
            0, 16, 32, 16, 0,
            0, 32, 64, 32, 0,
            0, 16, 32, 16, 0,
            0, 0, 0, 0, 0
        ), refine(FEATHER, 1, tile, bounds) { _, _ -> 255 })

        // Rounding the intermediate 1/2 and then the final 1/2 would incorrectly leave one.
        val tiny = refine(FEATHER, 1, ProSelectionTile(1, 1), bounds) { _, _ -> 1 }
        assertEquals(0, tiny.single().unsigned())
    }

    @Test fun independentlyChecksSignedHalosAndAllTileSeamsAgainstDirectConvolution() {
        val bounds = ProSelectionBounds(17, 13, -4, -6)
        val whole = ProSelectionTile(27, 21, -8, -9)
        val value: (Int, Int) -> Int = { x, y ->
            if ((x + y) % 5 == 0) 255 else (x * x * 29 + y * 97 + 13) and 255
        }
        for (kind in ProSelectionRefinementKind.entries) {
            val radius = 4
            val baseline = refine(kind, radius, whole, bounds, value)
            assertArrayEquals("Direct global oracle for $kind", direct(kind, radius, whole, bounds, value), baseline)
            val stitched = ByteArray(whole.size)
            for ((top, height) in listOf(0 to 1, 1 to 7, 8 to 13)) {
                for ((left, width) in listOf(0 to 3, 3 to 11, 14 to 13)) {
                    val tile = ProSelectionTile(width, height, whole.columnOffset + left, whole.rowOffset + top)
                    val actual = refine(kind, radius, tile, bounds, value)
                    for (row in 0 until height) {
                        actual.copyInto(stitched, (top + row) * whole.width + left, row * width, (row + 1) * width)
                    }
                }
            }
            assertArrayEquals("Every signed tile seam for $kind", baseline, stitched)
        }
    }

    @Test fun identityReadsOnlyTheInBoundsIntersectionAndEmptySourcesStayClear() {
        val bounds = ProSelectionBounds(2, 2, -2, 5)
        val tile = ProSelectionTile(4, 3, -3, 4)
        val inputs = mutableListOf<ProSelectionTile>()
        val output = ByteArray(tile.size + 2) { 77 }
        ProSelectionRefinement.fill(GROW, 0, tile, bounds, output) { source, pixels ->
            inputs += source
            pixels.fill(149.toByte(), toIndex = source.size)
        }
        assertEquals(listOf(ProSelectionTile(2, 2, -2, 5)), inputs)
        assertArrayEquals(byteArrayOf(0, 0, 0, 0, 0, 149.toByte(), 149.toByte(), 0,
            0, 149.toByte(), 149.toByte(), 0, 77, 77), output)

        for (kind in ProSelectionRefinementKind.entries) {
            ProSelectionRefinement.fill(kind, 3, tile, ProSelectionBounds(0, 4, -2, 5), output) { _, _ ->
                error("Empty input must not make a halo request")
            }
            assertArrayEquals(ByteArray(tile.size), output.copyOf(tile.size))
            assertArrayEquals(byteArrayOf(77, 77), output.copyOfRange(tile.size, output.size))
        }
    }

    @Test fun maxRadiusSplitsWideSourceHalosWithoutBreakingUniformCoverage() {
        val tile = ProSelectionTile(ProSelectionTile.MAX_WIDTH, 4, -43, -20)
        val radius = ProSelectionRefinement.MAX_RADIUS
        val bounds = ProSelectionBounds(tile.width + 2 * radius, tile.height + 2 * radius,
            tile.columnOffset - radius, tile.rowOffset - radius)
        for (kind in ProSelectionRefinementKind.entries) {
            val requests = mutableListOf<ProSelectionTile>()
            val output = ByteArray(tile.size)
            ProSelectionRefinement.fill(kind, radius, tile, bounds, output) { source, scratch ->
                requests += source
                assertTrue(source.size <= ProSelectionTile.MAX_PIXELS)
                assertTrue(source.columnOffset >= bounds.columnOffset && source.rowOffset >= bounds.rowOffset)
                assertTrue(source.columnOffset.toLong() + source.width <= bounds.right)
                assertTrue(source.rowOffset.toLong() + source.height <= bounds.bottom)
                scratch.fill(237.toByte(), toIndex = source.size)
            }
            assertTrue(requests.any { it.width == ProSelectionTile.MAX_WIDTH })
            assertTrue(requests.any { it.columnOffset > bounds.columnOffset })
            assertEquals(bounds.width * bounds.height, requests.sumOf { it.size })
            assertArrayEquals(ByteArray(tile.size) { 237.toByte() }, output)
        }
    }

    @Test fun signedIntegerExtremesNeverWrapWhenSamplingTheHalo() {
        val bounds = ProSelectionBounds(2, 2, Int.MIN_VALUE, Int.MAX_VALUE - 1)
        val tile = ProSelectionTile(2, 2, bounds.columnOffset, bounds.rowOffset)
        assertArrayEquals(ByteArray(4) { 190.toByte() }, refine(GROW, 1, tile, bounds) { _, _ -> 190 })
        assertArrayEquals(ByteArray(4), refine(SHRINK, 1, tile, bounds) { _, _ -> 190 })
        assertArrayEquals(ByteArray(4) { 107 }, refine(FEATHER, 1, tile, bounds) { _, _ -> 190 })
    }

    @Test fun cancellationDuringReadAndComputationKeepsTheEntireDestinationUnchanged() {
        val tile = ProSelectionTile(64, 8, -3, 8)
        val bounds = ProSelectionBounds(100, 100, -20, -20)
        val output = ByteArray(tile.size + 3) { 73 }
        val sentinel = output.copyOf()
        assertThrows(Canceled::class.java) {
            ProSelectionRefinement.fill(GROW, 3, tile, bounds, output) { source, scratch ->
                scratch.fill(120, toIndex = source.size)
                throw Canceled()
            }
        }
        assertArrayEquals(sentinel, output)

        var read = false
        var checksAfterRead = 0
        assertThrows(Canceled::class.java) {
            ProSelectionRefinement.fill(FEATHER, 3, tile, bounds, output, checkActive = {
                if (read && ++checksAfterRead == 6) throw Canceled()
            }) { source, scratch ->
                scratch.fill(120, toIndex = source.size)
                read = true
            }
        }
        assertArrayEquals(sentinel, output)
        ProSelectionRefinement.fill(FEATHER, 3, tile, bounds, output) { source, scratch ->
            scratch.fill(120, toIndex = source.size)
        }
        assertArrayEquals(ByteArray(tile.size) { 120 }, output.copyOf(tile.size))
        assertArrayEquals(byteArrayOf(73, 73, 73), output.copyOfRange(tile.size, output.size))
    }

    @Test fun invalidBoundsRadiusAndDestinationCannotInvokeTheReader() {
        val tile = ProSelectionTile(2, 2)
        val bounds = ProSelectionBounds(3, 3)
        val output = ByteArray(tile.size) { 73 }
        for (radius in listOf(-1, ProSelectionRefinement.MAX_RADIUS + 1)) {
            assertThrows(IllegalArgumentException::class.java) {
                ProSelectionRefinement.fill(GROW, radius, tile, bounds, output) { _, _ -> error("Must preflight") }
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProSelectionRefinement.fill(FEATHER, 1, tile, bounds, ByteArray(tile.size - 1)) { _, _ ->
                error("Must preflight")
            }
        }
        assertThrows(IllegalArgumentException::class.java) { ProSelectionBounds(-1, 3) }
        assertThrows(IllegalArgumentException::class.java) { ProSelectionBounds(2, 2, Int.MAX_VALUE, 0) }
        assertArrayEquals(ByteArray(tile.size) { 73 }, output)
    }

    private fun refine(
        kind: ProSelectionRefinementKind, radius: Int, tile: ProSelectionTile,
        bounds: ProSelectionBounds, source: (Int, Int) -> Int
    ): ByteArray = ByteArray(tile.size).also { output ->
        ProSelectionRefinement.fill(kind, radius, tile, bounds, output) { read, scratch ->
            for (y in 0 until read.height) for (x in 0 until read.width) {
                assertTrue(read.columnOffset >= bounds.columnOffset && read.rowOffset >= bounds.rowOffset)
                assertTrue(read.columnOffset.toLong() + read.width <= bounds.right)
                assertTrue(read.rowOffset.toLong() + read.height <= bounds.bottom)
                scratch[y * read.width + x] = source(read.columnOffset + x, read.rowOffset + y).toByte()
            }
        }
    }

    private fun direct(
        kind: ProSelectionRefinementKind, radius: Int, tile: ProSelectionTile,
        bounds: ProSelectionBounds, source: (Int, Int) -> Int
    ): ByteArray = ByteArray(tile.size) { index ->
        val x = tile.columnOffset + index % tile.width
        val y = tile.rowOffset + index / tile.width
        var max = 0
        var min = 255
        var weighted = 0
        var weightSum = 0
        for (dy in -radius..radius) for (dx in -radius..radius) {
            val sx = x + dx
            val sy = y + dy
            val pixel = if (sx >= bounds.columnOffset && sx < bounds.right &&
                sy >= bounds.rowOffset && sy < bounds.bottom) source(sx, sy) else 0
            if (dx * dx + dy * dy <= radius * radius) {
                max = maxOf(max, pixel)
                min = minOf(min, pixel)
            }
            val weight = (radius + 1 - abs(dx)) * (radius + 1 - abs(dy))
            weighted += pixel * weight
            weightSum += weight
        }
        when (kind) {
            GROW -> max
            SHRINK -> min
            FEATHER -> (weighted + weightSum / 2) / weightSum
        }.toByte()
    }

    private fun Byte.unsigned() = toInt() and 255

    private class Canceled : RuntimeException()
}
