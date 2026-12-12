package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProGroupMaskTest {
    @Test fun stableOwnerAndVersionGateProjectionAndNormalizedInputCoordinates() {
        val record = mask(artboard = ProPixelSize(100, 50))
        assertEquals(record, ProGroupMask(MASK_ID, GROUP_ID, ProPixelSize(100, 50)))
        assertEquals(record.hashCode(), record.copy().hashCode())
        assertNotEquals(record, record.copy(groupId = OTHER_GROUP))
        assertNull(record.samplerFor(OTHER_GROUP, ProPixelSize(90, 30)))
        assertNull(record.samplerFor(GROUP_ID, ProPixelSize(1, 12_001)))
        assertNull(record.samplerFor(GROUP_ID, ProPixelSize(Int.MAX_VALUE, Int.MAX_VALUE)))
        val sampler = requireNotNull(record.samplerFor(GROUP_ID, ProPixelSize(90, 30)))
        assertEquals(ProMaskPoint(.25f, .75f), sampler.pointAt(22.5, 22.5))
        assertEquals(ProMaskPoint(1f, 1f), sampler.pointAt(90.0, 30.0))
        assertNull(sampler.pointAt(-.001, 10.0))
        assertNull(sampler.pointAt(90.001, 10.0))
        assertNull(sampler.pointAt(50.0, Double.NaN))

        assertThrows(IllegalArgumentException::class.java) { record.copy(id = GROUP_ID) }
        assertThrows(IllegalArgumentException::class.java) { record.copy(id = NIL_UUID) }
        assertThrows(IllegalArgumentException::class.java) { record.copy(groupId = NIL_UUID) }
        assertThrows(IllegalArgumentException::class.java) { record.copy(groupId = "layer-name") }
        assertThrows(IllegalArgumentException::class.java) { record.copy(version = ProGroupMask.VERSION + 1) }
        assertThrows(IllegalArgumentException::class.java) { record.copy(artboard = ProPixelSize(12_001, 1)) }
        assertThrows(IllegalArgumentException::class.java) { record.copy(density = -1) }
        assertThrows(IllegalArgumentException::class.java) { record.copy(density = 256) }
    }

    @Test fun neutralEmptyAndDisabledAreSeparateStatesWithZeroOutsideTheArtboard() {
        val size = ProPixelSize(4, 3)
        val full = ProSelectionTile(6, 5, -1, -1)
        val expected = ByteArray(full.size) {
            if (it % 6 in 1..4 && it / 6 in 1..3) (-1).toByte() else 0.toByte()
        }
        val ordinary = mask(artboard = size)
        assertArrayEquals(expected, render(ordinary, size, full))
        val empty = ordinary.copy(selection = ProCompoundSelection())
        assertArrayEquals(ByteArray(full.size), render(empty, size, full))
        assertArrayEquals(expected, render(empty.copy(inverted = true), size, full))
        assertArrayEquals(ByteArray(full.size), render(ordinary.copy(inverted = true), size, full))
        assertArrayEquals(expected, render(empty.copy(enabled = false), size, full))
        assertArrayEquals(expected, render(empty.copy(density = 0), size, full))
    }

    @Test fun fractionalVectorCoverageIsTheBaseForOrderedPaintThenInvertAndDensity() {
        val half = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
            ProSelectionShape.Rectangle(0.0, 0.0, .5, 1.0))))
        val conceal = ProMaskStroke(listOf(ProMaskPoint(.125f, .5f)), .5f, target = 0, hardness = .5f)
        val reveal = ProMaskStroke(listOf(ProMaskPoint(.125f, .5f)), .5f, target = 200, hardness = .5f)
        val base = mask(artboard = ProPixelSize(1, 1), selection = half)
        assertEquals(128, onePixel(base))
        val first = requireNotNull(base.append(conceal))
        val second = requireNotNull(first.append(reveal))
        assertEquals(MASK_ID, second.id)
        assertEquals(GROUP_ID, second.groupId)
        assertEquals(half, second.selection)
        assertEquals(listOf(conceal, reveal), second.coverage.strokes)
        assertTrue(base.coverage.strokes.isEmpty())
        assertEquals(listOf(conceal), first.coverage.strokes)
        // Both strokes have exactly half influence, at distance .375 and a .25.. .5 soft ramp.
        assertEquals(64, onePixel(first))
        assertEquals(132, onePixel(second))
        assertEquals(82, onePixel(second.copy(coverage = ProMaskCoverage(listOf(reveal, conceal)))))
        assertEquals(123, onePixel(second.copy(inverted = true)))
        assertEquals(189, onePixel(second.copy(inverted = true, density = 128)))
        assertEquals(193, onePixel(second.copy(density = 128)))
    }

    @Test fun referenceArtboardBrushMetricSurvivesOutputAspectChangesAndTileSeams() {
        val reference = ProPixelSize(100, 50)
        val stroke = ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .125f, target = 37)
        val record = requireNotNull(mask(artboard = reference).append(stroke))
        for (size in listOf(ProPixelSize(40, 20), ProPixelSize(40, 40))) {
            val tile = ProSelectionTile(46, size.height + 8, -3, -4)
            val expected = ByteArray(tile.size) { index ->
                val x = tile.columnOffset + index % tile.width
                val y = tile.rowOffset + index / tile.width
                if (x !in 0 until size.width || y !in 0 until size.height) 0.toByte()
                else {
                    val dx = ((x + .5) / size.width - .5) * reference.width
                    val dy = ((y + .5) / size.height - .5) * reference.height
                    if (dx * dx + dy * dy <= 6.25 * 6.25) 37.toByte() else (-1).toByte()
                }
            }
            val sampler = requireNotNull(record.samplerFor(GROUP_ID, size))
            val whole = ByteArray(tile.size)
            sampler.fill(tile, whole)
            assertArrayEquals(expected, whole)
            assertTrue(whole.any { it.toInt() == 37 })
            val assembled = ByteArray(tile.size)
            for ((left, width) in listOf(0 to 5, 5 to 16, 21 to 25)) {
                for ((top, height) in listOf(0 to 9, 9 to 4, 13 to tile.height - 13)) {
                    val box = ProSelectionTile(width, height, tile.columnOffset + left, tile.rowOffset + top)
                    val bytes = ByteArray(box.size)
                    sampler.fill(box, bytes)
                    for (row in 0 until height) {
                        bytes.copyInto(assembled, (top + row) * tile.width + left, row * width, (row + 1) * width)
                    }
                }
            }
            assertArrayEquals(expected, assembled)
        }
    }

    @Test fun paintAppendKeepsImmutableSnapshotsAndRejectsExactCountAndPointOverruns() {
        val points = mutableListOf(ProMaskPoint(.5f, .5f))
        val stroke = ProMaskStroke(points, .125f, 0)
        val first = requireNotNull(mask().append(stroke))
        points.clear()
        assertEquals(listOf(ProMaskPoint(.5f, .5f)), first.coverage.strokes.single().points)
        assertThrows(UnsupportedOperationException::class.java) {
            (first.coverage.strokes as MutableList<ProMaskStroke>).clear()
        }
        val many = first.copy(coverage = ProMaskCoverage(List(ProMaskCoverage.MAX_STROKES) { stroke }))
        assertNull(many.append(stroke))
        assertEquals(ProMaskCoverage.MAX_STROKES, many.coverage.strokes.size)

        val long = ProMaskStroke(List(ProMaskCoverage.MAX_POINTS_PER_STROKE) { ProMaskPoint(.25f, .25f) }, .125f, 0)
        val full = first.copy(coverage = ProMaskCoverage(
            List(ProMaskCoverage.MAX_POINTS / ProMaskCoverage.MAX_POINTS_PER_STROKE) { long }))
        assertNull(full.append(stroke))
        assertEquals(ProMaskCoverage.MAX_POINTS, full.coverage.strokes.sumOf { it.points.size })
        assertEquals(1, first.coverage.strokes.size)
    }

    @Test fun cancelledRasterLeavesOutputAndTailUntouchedAndSamplerCanRetry() {
        val size = ProPixelSize(64, 32)
        val record = requireNotNull(mask(artboard = size).append(
            ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .25f, target = 0)))
        val sampler = requireNotNull(record.samplerFor(GROUP_ID, size))
        val tile = ProSelectionTile(size.width, size.height)
        val output = ByteArray(tile.size + 2) { 91 }
        var calls = 0
        assertThrows(Canceled::class.java) { sampler.fill(tile, output) { if (++calls == 9) throw Canceled() } }
        assertArrayEquals(ByteArray(output.size) { 91 }, output)
        sampler.fill(tile, output)
        assertEquals(0, output[16 * size.width + 32].toInt() and 255)
        assertEquals(255, output[0].toInt() and 255)
        assertArrayEquals(byteArrayOf(91, 91), output.copyOfRange(tile.size, output.size))
    }

    @Test fun groupPressureUsesItsReferenceArtboardAndAppliesDensityAfterPaintAtAnyOutputSize() {
        val reference = ProPixelSize(96, 48)
        val stroke = ProMaskStroke(
            listOf(ProMaskPoint(.5f, .5f)), .125f, target = 0, pressureSamples = listOf(192)
        )
        val record = requireNotNull(mask(artboard = reference).append(stroke))
        for (size in listOf(reference, ProPixelSize(60, 60))) {
            val region = ProSelectionTile(21, 19, size.width / 2 - 10, size.height / 2 - 9)
            for ((density, centerAlpha) in listOf(255 to 63, 128 to 159)) {
                val expected = ByteArray(region.size) { index ->
                    val x = region.columnOffset + index % region.width
                    val y = region.rowOffset + index / region.width
                    val dx = ((x + .5) / size.width - .5) * 96
                    val dy = ((y + .5) / size.height - .5) * 48
                    if (dx * dx + dy * dy <= 36.0) centerAlpha.toByte() else 0xff.toByte()
                }
                val current = record.copy(density = density)
                assertArrayEquals(expected, render(current, size, region))
                val seam = ProSelectionTile(3, 3, size.width / 2 - 1, size.height / 2 - 1)
                assertArrayEquals(ByteArray(9) { centerAlpha.toByte() }, render(current, size, seam))
                assertArrayEquals(ByteArray(9) { 0xff.toByte() }, render(current.copy(enabled = false), size, seam))
            }
        }
    }

    @Test fun effectOpacityIsIndependentFromFlowPartialAndWholeGroupMasks() {
        val size = ProPixelSize(1, 1)
        val effectId = "30000000-0000-0000-0000-000000000001"
        val ordinary = mask(artboard = size)
        val center = listOf(ProMaskPoint(.5f, .5f))
        val reduced = ProMaskStroke(center, .5f, target = 0, opacityPercent = 50)
        assertNull("Whole-Group paint still requires full opacity", ordinary.append(reduced))
        assertThrows(IllegalArgumentException::class.java) {
            ordinary.copy(coverage = ProMaskCoverage(listOf(reduced)))
        }
        val owned = ordinary.copy(effectId = effectId)
        val authored = requireNotNull(owned.append(reduced))
        assertEquals(128, onePixel(authored))
        assertThrows(IllegalArgumentException::class.java) { authored.copy(effectId = null) }
        assertThrows(IllegalArgumentException::class.java) { authored.copy(effectId = MASK_ID) }
        assertThrows(IllegalArgumentException::class.java) { authored.copy(effectId = GROUP_ID) }
        assertThrows(IllegalArgumentException::class.java) { authored.copy(effectId = NIL_UUID) }

        fun stroke(points: List<ProMaskPoint>, target: Int = 0, opacity: Int = 50, flow: Int? = null) =
            ProMaskStroke(points, .5f, target, opacityPercent = opacity, flowPercent = flow)
        fun value(stroke: ProMaskStroke) = onePixel(requireNotNull(owned.append(stroke)))
        val retraced = listOf(ProMaskPoint(.25f, .5f), ProMaskPoint(.75f, .5f), ProMaskPoint(.25f, .5f))
        assertEquals("Continuous retrace mixes once at stroke opacity", 128, value(stroke(retraced)))
        assertEquals("Full opacity remains full strength", 0, value(stroke(retraced, opacity = 100)))
        assertEquals("Partial coverage is the independent paint target", 192, value(stroke(center, target = 128)))
        assertEquals("One 50% Flow dab mixed at 50% stroke opacity", 191, value(stroke(center, flow = 50)))
        val twoDabs = listOf(ProMaskPoint(.25f, .5f), ProMaskPoint(.5f, .5f))
        assertEquals("Two 50% Flow dabs accumulate before stroke opacity", 159, value(stroke(twoDabs, flow = 50)))
        assertEquals("Full stroke opacity has the same independent Flow accumulation", 64,
            value(stroke(twoDabs, opacity = 100, flow = 50)))
        assertEquals("Separate strokes remain separately ordered", 64,
            onePixel(requireNotNull(authored.append(reduced))))
    }

    private fun render(record: ProGroupMask, size: ProPixelSize, tile: ProSelectionTile): ByteArray =
        ByteArray(tile.size).also { requireNotNull(record.samplerFor(GROUP_ID, size)).fill(tile, it) }

    private fun onePixel(record: ProGroupMask): Int =
        render(record, ProPixelSize(1, 1), ProSelectionTile(1, 1)).single().toInt() and 255

    private fun mask(
        artboard: ProPixelSize = ProPixelSize(64, 32),
        selection: ProCompoundSelection? = null
    ) = ProGroupMask(MASK_ID, GROUP_ID, artboard, selection)

    private class Canceled : RuntimeException()

    private companion object {
        const val MASK_ID = "10000000-0000-0000-0000-000000000001"
        const val GROUP_ID = "20000000-0000-0000-0000-000000000001"
        const val OTHER_GROUP = "20000000-0000-0000-0000-000000000002"
        const val NIL_UUID = "00000000-0000-0000-0000-000000000000"
    }
}
