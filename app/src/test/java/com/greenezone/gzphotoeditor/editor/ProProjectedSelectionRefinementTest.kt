package com.greenezone.gzphotoeditor.editor

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ProProjectedSelectionRefinementTest {
    @Test fun nativeDiskUsesAuthoredPixelDistancesAndNoDiagonalRegrowth() {
        val artboard = ProPixelSize(8, 8)
        val selection = rectangle(.375, .375, .625, .625)
        val sampler = refined(selection, artboard, ProAuthoredSelectionStep.GROW, 1)
        val output = pixels(sampler, ProSelectionTile(8, 8))
        val expected = IntArray(64) { index ->
            val x = index % 8
            val y = index / 8
            if (x in 3..4 && y in 2..5 || x in 2..5 && y in 3..4) 255 else 0
        }
        assertArrayEquals(expected, output)
    }

    @Test fun oneNativeRadiusHasTheSameMaskUnderRotationAndTileSplits() {
        val artboard = ProPixelSize(136, 40)
        val selection = rectangle(126.0 / 136, 28.0 / 40, 131.0 / 136, 35.0 / 40)
        val native = refined(selection, artboard, ProAuthoredSelectionStep.SHRINK, 1)
        val full = pixels(native, ProSelectionTile(136, 40))
        val rotated = ProProjectedSelectionRefinement(selection,
            ProAuthoredSelectionRefinement(artboard, ProAuthoredSelectionStep.SHRINK, 1),
            ProSelectionProjection(40.0, 0.0, 0.0, 136.0, -40.0, 0.0))
        val whole = pixels(rotated, ProSelectionTile(40, 128)) +
            pixels(rotated, ProSelectionTile(40, 8, rowOffset = 128))
        val expect = IntArray(40 * 136) { i -> full[(39 - i % 40) * 136 + i / 40] }
        assertArrayEquals(expect, whole)
        val split = pixels(rotated, ProSelectionTile(14, 7, 20, 125))
        assertArrayEquals(IntArray(14 * 7) { i -> expect[(125 + i / 14) * 40 + 20 + i % 14] }, split)
        // Guaranteed interior and clipped exterior of the independently authored rectangle.
        assertEquals(255, full[32 * 136 + 128])
        assertEquals(0, full[28 * 136 + 128])
        assertEquals(0, full[32 * 136 + 131])
    }

    @Test fun featherUsesOneAuthoredGridRegardlessOfPreviewScaleAndPreservesCancellation() {
        val size = ProPixelSize(8, 8)
        val selection = rectangle(.25, .25, .75, .75)
        val native = refined(selection, size, ProAuthoredSelectionStep.FEATHER, 1)
        val original = pixels(native, ProSelectionTile(8, 8))
        val tripled = ProProjectedSelectionRefinement(selection,
            ProAuthoredSelectionRefinement(size, ProAuthoredSelectionStep.FEATHER, 1),
            ProSelectionProjection.canvas(24, 24))
        val output = pixels(tripled, ProSelectionTile(24, 24))
        for (y in 0 until 8) for (x in 0 until 8) {
            assertEquals(original[y * 8 + x], output[(3 * y + 1) * 24 + 3 * x + 1])
        }
        assertEquals(16, original[1 * 8 + 1])
        assertEquals(191, original[2 * 8 + 3])
        val untouched = ByteArray(80) { 37 }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            tripled.fill(ProSelectionTile(8, 8), untouched) {
                if (++checks == 4) throw CancellationException()
            }
        }
        assertArrayEquals(ByteArray(80) { 37 }, untouched)
    }

    private fun rectangle(left: Double, top: Double, right: Double, bottom: Double) =
        ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
            ProSelectionShape.Rectangle(left, top, right, bottom))))

    private fun refined(
        source: ProCompoundSelection, artboard: ProPixelSize, type: ProAuthoredSelectionStep, radius: Int
    ) = ProProjectedSelectionRefinement(source, ProAuthoredSelectionRefinement(artboard, type, radius),
        ProSelectionProjection.canvas(artboard.width, artboard.height))

    private fun pixels(sampler: ProProjectedSelectionRefinement, tile: ProSelectionTile): IntArray {
        val output = ByteArray(tile.size)
        sampler.fill(tile, output)
        return IntArray(output.size) { output[it].toInt() and 255 }
    }
}
