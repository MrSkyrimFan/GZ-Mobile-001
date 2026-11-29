package com.greenezone.gzphotoeditor.editor

import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProSubjectExtractionTest {
    private val keepColor = 0xff19d040.toInt()
    private val removeColor = 0xffb43098.toInt()

    @Test
    fun isolatesAnAngledSilhouetteWithThinBranchAndAnExplicitInteriorHole() {
        val size = ProPixelSize(13, 9)
        val basis = makeBasis(size)
        fun belongs(column: Int, row: Int): Boolean =
            ((column in 3..9 && row in 2..6 && (column != 3 || row >= 4)) ||
                (column in 10..11 && row == 4)) && (column != 6 || row != 4)
        val original = IntArray(size.pixelCount.toInt()) { index ->
            if (belongs(index % size.width, index / size.width)) keepColor else removeColor
        }
        val before = original.copyOf()
        val hints = listOf(
            makeHint(1, ProSubjectHintKind.KEEP, size, 4 to 4, 5 to 4),
            makeHint(2, ProSubjectHintKind.REMOVE, size, 0 to 0),
            makeHint(3, ProSubjectHintKind.REMOVE, size, 6 to 4)
        )
        val result = extract(ProSubjectGuidance(basis, hints), size, original)
        assertEquals(basis, result.basis)
        assertEquals(size, result.sampleSize)
        for (row in 0 until size.height) {
            for (column in 0 until size.width) {
                assertEquals("mask at ($column, $row)", if (belongs(column, row)) 255 else 0,
                    result.coverageAt(column, row))
            }
        }
        assertArrayEquals(before, original)
    }

    @Test
    fun equalColorHintsGiveAnExactSoftBandAndHardModeBreaksTiesTowardRemove() {
        val size = ProPixelSize(7, 1)
        val basis = makeBasis(size)
        val source = IntArray(7) { 0x6f34264b }
        val guides = listOf(
            makeHint(1, ProSubjectHintKind.KEEP, size, 0 to 0),
            makeHint(2, ProSubjectHintKind.REMOVE, size, 6 to 0)
        )
        val guidance = ProSubjectGuidance(basis, guides, ProSubjectSettings(192, 4))
        val soft = extract(guidance, size, source)
        assertArrayEquals(intArrayOf(255, 255, 191, 128, 64, 0, 0), row(soft))
        val hard = extract(guidance.withSettings(ProSubjectSettings(192, 0)), size, source)
        assertArrayEquals(intArrayOf(255, 255, 255, 0, 0, 0, 0), row(hard))
        assertEquals(255, soft.coverageAt(0, 0))
        assertEquals(111, source[0] ushr 24)
    }

    @Test
    fun transparentInputIsBackgroundAndHiddenRgbCannotChangeAnyVisibleCoverage() {
        val size = ProPixelSize(7, 2)
        val basis = makeBasis(size)
        val keepTrace = makeHint(1, ProSubjectHintKind.KEEP, size, 1 to 0, 1 to 1)
        val guidance = ProSubjectGuidance(basis, listOf(keepTrace), ProSubjectSettings(192, 1))
        val source = IntArray(size.pixelCount.toInt()) { index ->
            if (index % size.width < 4) 0x80406080.toInt() else 0x0000ff00
        }
        val editedHidden = IntArray(source.size) { index ->
            if (index % size.width < 4) source[index] else 0x00ff00ff
        }
        val first = extract(guidance, size, source)
        val second = extract(guidance, size, editedHidden)
        assertEquals(first, second)
        for (column in 0 until size.width) {
            assertEquals(if (column < 4) 255 else 0, first.coverageAt(column, 0))
        }

        val onClear = ProSubjectGuidance(basis, listOf(makeHint(2, ProSubjectHintKind.KEEP, size, 6 to 0)))
        assertSame(ProSubjectResult.KeepHintRequired, ProSubjectExtraction.solve(onClear, basis, size, source))
    }

    @Test
    fun revisingOrUndoingAnOrderedHintKeepsOtherHintIdsAndRecomputesFromTheSameSource() {
        val size = ProPixelSize(9, 1)
        val basis = makeBasis(size)
        val source = IntArray(size.width) { keepColor }
        val base = ProSubjectGuidance(basis, listOf(
            makeHint(1, ProSubjectHintKind.KEEP, size, 0 to 0),
            makeHint(2, ProSubjectHintKind.REMOVE, size, 8 to 0)
        ), ProSubjectSettings(128, 0))
        val keepStroke = makeHint(3, ProSubjectHintKind.KEEP, size, 3 to 0, 5 to 0)
        val removeStroke = makeHint(4, ProSubjectHintKind.REMOVE, size, 4 to 0)
        val added = checkNotNull(base.append(keepStroke))
        val withOverlap = checkNotNull(added.append(removeStroke))
        assertEquals(255, extract(added, size, source).coverageAt(4, 0))
        assertEquals(0, extract(withOverlap, size, source).coverageAt(4, 0))

        val movedRemove = makeHint(4, ProSubjectHintKind.REMOVE, size, 7 to 0)
        val revised = checkNotNull(withOverlap.replace(movedRemove))
        assertEquals(listOf(id(1), id(2), id(3), id(4)), revised.hints.map { it.id })
        assertEquals(255, extract(revised, size, source).coverageAt(4, 0))
        assertEquals(0, extract(revised, size, source).coverageAt(7, 0))
        assertEquals(added, withOverlap.remove(id(4)))
        assertEquals(extract(added, size, source), extract(checkNotNull(withOverlap.remove(id(4))), size, source))
        assertNotEquals(extract(base, size, source), extract(added, size, source))
        assertNull(added.append(keepStroke))
        assertNull(added.remove(id(10)))
    }

    @Test
    fun comparesEveryPixelAgainstIndependentRepeatedRelaxationOnAPremultipliedColorGraph() {
        val size = ProPixelSize(8, 6)
        val basis = makeBasis(size)
        val source = IntArray(size.pixelCount.toInt()) { n ->
            val alpha = if (n == 18 || n == 19) 0 else 80 + (n * 11) % 176
            (alpha shl 24) or (((n * 27) % 256) shl 16) or (((n * 47) % 256) shl 8) or ((n * 73) % 256)
        }
        val fg = listOf(0, 14)
        val bg = listOf(18, 19, 24, 47)
        val hints = listOf(
            makeHint(1, ProSubjectHintKind.KEEP, size, 0 to 0),
            makeHint(2, ProSubjectHintKind.KEEP, size, 6 to 1),
            makeHint(3, ProSubjectHintKind.REMOVE, size, 0 to 3),
            makeHint(4, ProSubjectHintKind.REMOVE, size, 7 to 5)
        )
        val settings = ProSubjectSettings(23, 9)
        val guidance = ProSubjectGuidance(basis, hints, settings)
        val actual = extract(guidance, size, source)
        val f = relaxationOracle(size, source, fg, settings.edgeSensitivity)
        val b = relaxationOracle(size, source, bg, settings.edgeSensitivity)
        for (i in source.indices) {
            val weight = when (i) {
                in fg -> 255
                in bg -> 0
                else -> {
                    val limit = settings.softSteps * 256.0
                    ((.5 + (b[i] - f[i]) / (2 * limit)).coerceIn(0.0, 1.0) * 255).roundToInt()
                }
            }
            assertEquals("graph pixel $i", weight, actual.coverageAt(i % size.width, i / size.width))
        }
    }

    @Test
    fun restoresAnOwnedCoverageSnapshotAndAffineTilesAgreeAtSeamsAndOutsideSource() {
        val basis = makeBasis(ProPixelSize(6, 6))
        val size = ProPixelSize(2, 2)
        val bytes = byteArrayOf(0, 100, 100, 200.toByte())
        val mask = ProSubjectMask.restore(basis, size, bytes)
        bytes.fill(0)
        assertEquals(200, mask.coverageAt(1, 1))
        val copy = mask.copySamples()
        copy[3] = 0
        assertEquals(200, mask.coverageAt(1, 1))
        assertEquals(100, mask.sample(.5, .5))
        assertEquals(0, mask.sample(1.01, .4))
        assertEquals(0, mask.sample(Double.NaN, .4))

        fun region(width: Int, height: Int, left: Int = 0, top: Int = 0) =
            ProMaskRegion(width, height, -.19, .21, .18, .03, .047, .19, left, top)
        val full = IntArray(22) { -1 }
        mask.write(region(7, 3), full)
        assertEquals(-1, full.last())
        assertEquals(0, full[0])
        val cut = IntArray(8)
        mask.write(region(4, 2, 3, 1), cut)
        assertArrayEquals(full.copyOfRange(10, 14) + full.copyOfRange(17, 21), cut)
        val out = IntArray(21) { 999 }
        var checks = 0
        assertCancelled {
            mask.write(region(7, 3), out, checkActive = { if (++checks == 3) throw CancellationException() })
        }
        assertArrayEquals(IntArray(21) { 999 }, out)
    }

    @Test
    fun rejectsStaleBindingsAbsentSeedsAndInvalidSamplingWithoutTouchingSource() {
        val size = ProPixelSize(7, 4)
        val basis = makeBasis(size)
        val source = IntArray(size.pixelCount.toInt()) { removeColor }
        val keep = makeHint(1, ProSubjectHintKind.KEEP, size, 0 to 0)
        val remove = makeHint(2, ProSubjectHintKind.REMOVE, size, 6 to 3)
        val guidance = ProSubjectGuidance(basis, listOf(keep, remove))
        val stale = basis.copy(source = basis.source.copy(sha256 = "c".repeat(64)))
        assertSame(ProSubjectResult.SourceChanged, ProSubjectExtraction.solve(guidance, stale, size, source))
        assertSame(ProSubjectResult.SourceChanged,
            ProSubjectExtraction.solve(guidance, basis.copy(placementId = "other"), size, source))
        assertSame(ProSubjectResult.KeepHintRequired,
            ProSubjectExtraction.solve(ProSubjectGuidance(basis, listOf(remove)), basis, size, source))
        assertSame(ProSubjectResult.RemoveHintRequired,
            ProSubjectExtraction.solve(ProSubjectGuidance(basis, listOf(keep)), basis, size, source))
        assertInvalid { ProSubjectExtraction.solve(guidance, basis, ProPixelSize(7, 1), IntArray(7)) }
        assertInvalid { ProSubjectExtraction.solve(guidance, basis, size, source.copyOf(source.size - 1)) }
        assertInvalid { ProSubjectMask.restore(basis, ProPixelSize(4, 2), ByteArray(7)) }
        assertArrayEquals(IntArray(source.size) { removeColor }, source)
    }

    @Test
    fun rejectsHintAndProxyCapsAndCancelsAStartedSolveWithoutChangingPixelsOrGuidance() {
        val size = ProPixelSize(128, 128)
        val basis = makeBasis(size)
        val source = IntArray(16_384) { keepColor }
        val h1 = makeHint(1, ProSubjectHintKind.KEEP, size, 64 to 64)
        val h2 = makeHint(2, ProSubjectHintKind.REMOVE, size, 0 to 0)
        val guidance = ProSubjectGuidance(basis, listOf(h1, h2))
        var checks = 0
        assertCancelled {
            ProSubjectExtraction.solve(guidance, basis, size, source) {
                if (++checks == 80) throw CancellationException()
            }
        }
        assertEquals(80, checks)
        assertEquals(listOf(h1, h2), guidance.hints)
        assertArrayEquals(IntArray(16_384) { keepColor }, source)
        assertTrue(extract(guidance, size, source).coverageAt(64, 64) == 255)
        assertInvalid { ProSubjectGuidance(basis, List(25) { makeHint(it + 10, ProSubjectHintKind.KEEP, size, 0 to 0) }) }
        val points = List(ProSubjectGuidance.MAX_POINTS) { ProMaskPoint(.5f, .5f) }
        val full = ProSubjectHint(id(6), ProSubjectHintKind.KEEP, points, .01f)
        assertNull(ProSubjectGuidance(basis, listOf(full)).append(h2))
        assertInvalid { ProSubjectSettings(257, 1) }
        val large = makeBasis(ProPixelSize(768, 768))
        assertInvalid { ProSubjectMask.restore(large, large.source.size, ByteArray(0)) }
    }

    private fun relaxationOracle(
        size: ProPixelSize,
        source: IntArray,
        seeds: List<Int>,
        sensitivity: Int
    ): IntArray {
        fun channels(pixel: Int): IntArray {
            val alpha = pixel ushr 24
            return intArrayOf(
                alpha,
                (((pixel ushr 16) and 255) * alpha / 255.0).roundToInt(),
                (((pixel ushr 8) and 255) * alpha / 255.0).roundToInt(),
                ((pixel and 255) * alpha / 255.0).roundToInt()
            )
        }
        data class Edge(val a: Int, val b: Int, val cost: Int)
        val edges = mutableListOf<Edge>()
        for (a in source.indices) for (b in (a + 1) until source.size) {
            val manhattan = abs(a % size.width - b % size.width) + abs(a / size.width - b / size.width)
            if (manhattan == 1) {
                val left = channels(source[a])
                val right = channels(source[b])
                val contrast = left.indices.sumOf { abs(left[it] - right[it]) }
                edges += Edge(a, b, 256 + sensitivity * contrast)
            }
        }
        var distances = IntArray(source.size) { if (it in seeds) 0 else Int.MAX_VALUE / 2 }
        repeat(source.size - 1) {
            val next = distances.copyOf()
            for (edge in edges) {
                next[edge.a] = minOf(next[edge.a], distances[edge.b] + edge.cost)
                next[edge.b] = minOf(next[edge.b], distances[edge.a] + edge.cost)
            }
            distances = next
        }
        return distances
    }

    private fun makeHint(number: Int, kind: ProSubjectHintKind, size: ProPixelSize, vararg points: Pair<Int, Int>) =
        ProSubjectHint(id(number), kind, points.map { (x, y) ->
            ProMaskPoint((x + .5f) / size.width, (y + .5f) / size.height)
        }, .0001f)

    private fun extract(guidance: ProSubjectGuidance, size: ProPixelSize, pixels: IntArray): ProSubjectMask =
        (ProSubjectExtraction.solve(guidance, guidance.basis, size, pixels) as ProSubjectResult.Extracted).mask

    private fun row(mask: ProSubjectMask): IntArray = IntArray(mask.sampleSize.width) { mask.coverageAt(it, 0) }

    private fun makeBasis(size: ProPixelSize): ProSubjectBasis =
        ProSubjectBasis(id(99), "subject-placement", ProMaskSourceRef("a".repeat(64), 412, size))

    private fun id(value: Int): String = "72000000-0000-4000-8000-" + value.toString().padStart(12, '0')

    private fun assertInvalid(action: () -> Unit) {
        try {
            action()
            fail("Expected invalid subject segmentation input")
        } catch (_: IllegalArgumentException) {
            return
        }
    }

    private fun assertCancelled(action: () -> Unit) {
        try {
            action()
            fail("Expected subject segmentation cancellation")
        } catch (_: CancellationException) {
            return
        }
    }
}
