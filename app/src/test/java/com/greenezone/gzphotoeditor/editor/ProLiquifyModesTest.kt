package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class ProLiquifyModesTest {
    private val size = ProPixelSize(192, 96)
    private val center = ProMaskPoint(.5f, .5f)
    private val radius = .20f

    @Test
    fun expandAndShrinkUseOppositePhysicalRadialOffsetsOnAnAsymmetricPhoto() {
        val expand = ProLiquifyWarp.create(record(stamp(11, ProLiquifyMode.EXPAND)))
        val shrink = ProLiquifyWarp.create(record(stamp(12, ProLiquifyMode.SHRINK)))
        val dx = 12.0
        val brushPixels = radius.toDouble() * size.height
        val k = 1.0 - dx * dx / (brushPixels * brushPixels)
        val offset = dx * k * k * .32
        val position = (96 + dx) / size.width
        assertEquals((108 - offset) / size.width, at(expand, position, .5)[0], 1e-8)
        assertEquals((108 + offset) / size.width, at(shrink, position, .5)[0], 1e-8)
        assertEquals(.5, at(expand, position, .5)[1], 0.0)
        assertEquals(.5, at(shrink, position, .5)[1], 0.0)
        assertArrayEquals(doubleArrayOf(.5, .5), at(expand, .5, .5), 0.0)
        assertArrayEquals(doubleArrayOf(.8, .7), at(shrink, .8, .7), 0.0)
        assertNull(expand.frozenMesh())
        assertTrue(expand.lastStrokeChanged)
        assertTrue(shrink.lastStrokeChanged)
    }

    @Test
    fun freezePreservesTheCurrentMapThenBlocksNewWarpAndPartialThawOnlyOpensItsOwnArea() {
        val push = ProLiquifyStroke(id(10), radius, 80, listOf(ProMaskPoint(.46f, .5f), ProMaskPoint(.50f, .5f)))
        val freeze = stamp(11, ProLiquifyMode.FREEZE, .22f)
        val expand = stamp(12, ProLiquifyMode.EXPAND)
        val thaw = stamp(13, ProLiquifyMode.THAW, .06f)
        val pushed = ProLiquifyWarp.create(record(push))
        val protected = ProLiquifyWarp.create(record(push, freeze))
        val blocked = ProLiquifyWarp.create(record(push, freeze, expand))
        for (x in listOf(.3, .49, .51, .55, .57, .8)) {
            assertArrayEquals(at(pushed, x, .5), at(protected, x, .5), 0.0)
            assertArrayEquals(at(protected, x, .5), at(blocked, x, .5), 0.0)
        }
        assertEquals(1.0, protected.frozenCoverage(.5, .5), 0.0)
        assertEquals(0.0, protected.frozenCoverage(.8, .8), 0.0)
        assertTrue(protected.lastStrokeChanged)
        assertFalse(blocked.lastStrokeChanged)
        val overlay = requireNotNull(protected.frozenMesh())
        assertEquals(193, overlay.columns)
        assertEquals(97, overlay.rows)
        val values = overlay.copyCoverage()
        assertEquals(-1, values[(overlay.rows / 2) * overlay.columns + overlay.columns / 2].toInt())
        assertEquals(0, values.first().toInt())
        values.fill(0)
        assertEquals(1.0, protected.frozenCoverage(.5, .5), 0.0)

        val reopened = ProLiquifyWarp.create(record(push, freeze, thaw, expand))
        assertEquals(0.0, reopened.frozenCoverage(.5, .5), 0.0)
        assertEquals(1.0, reopened.frozenCoverage(.55, .5), 0.0)
        assertArrayEquals(at(protected, .55, .5), at(reopened, .55, .5), 0.0)
        assertTrue(at(protected, .51, .5)[0] != at(reopened, .51, .5)[0])
        assertTrue(reopened.lastStrokeChanged)

        val redundant = ProLiquifyWarp.create(record(freeze, stamp(16, ProLiquifyMode.FREEZE, .22f)))
        assertFalse(redundant.lastStrokeChanged)
        val thawWhole = stamp(17, ProLiquifyMode.THAW, .22f)
        val released = ProLiquifyWarp.create(record(freeze, thawWhole))
        assertNull(released.frozenMesh())
        assertEquals(0.0, released.frozenCoverage(.5, .5), 0.0)
        assertArrayEquals(doubleArrayOf(.53, .5), at(released, .53, .5), 0.0)
    }

    @Test
    fun fixedSpacingAndBoundsApplyToShapesAndProtectionAsWellAsLegacyPush() {
        val a = ProMaskPoint(.4375f, .5f)
        val b = ProMaskPoint(.5625f, .5f)
        for (mode in listOf(ProLiquifyMode.EXPAND, ProLiquifyMode.SHRINK, ProLiquifyMode.FREEZE)) {
            val direct = ProLiquifyWarp.create(record(ProLiquifyStroke(id(11), radius, 100, listOf(a, b), mode)))
            val sampled = ProLiquifyWarp.create(record(ProLiquifyStroke(id(12), radius, 100, listOf(a, center, b), mode)))
            for (x in listOf(.40, .45, .50, .55, .60)) {
                assertArrayEquals(at(direct, x, .54), at(sampled, x, .54), 1e-8)
                assertEquals(direct.frozenCoverage(x, .54), sampled.frozenCoverage(x, .54), 0.0)
            }
        }

        val length = listOf(ProMaskPoint(.1f, .5f), ProMaskPoint(.9f, .5f))
        val big = ProLiquifyStroke(id(15), .035f, 100, length, ProLiquifyMode.FREEZE)
        val other = ProLiquifyStroke(id(16), .035f, 100, length, ProLiquifyMode.SHRINK)
        assertTrue(runCatching { record(big, other) }.isFailure)
        assertTrue(runCatching { ProLiquifyStroke(id(15), radius, 50, listOf(center), ProLiquifyMode.FREEZE) }.isFailure)
        assertTrue(runCatching { ProLiquifyStroke(id(15), radius, 100, listOf(center)) }.isFailure)

        val authored = record(stamp(13, ProLiquifyMode.EXPAND))
        var checks = 0
        assertTrue(runCatching {
            ProLiquifyWarp.create(authored) {
                if (++checks == 7) throw CancellationException("stop")
            }
        }.exceptionOrNull() is CancellationException)
        assertEquals(listOf(center), authored.strokes.single().points)
        assertTrue(ProLiquifyWarp.create(authored).lastStrokeChanged)
    }

    private fun stamp(number: Int, mode: ProLiquifyMode, radius: Float = this.radius) =
        ProLiquifyStroke(id(number), radius, 100, listOf(center), mode)

    private fun record(vararg strokes: ProLiquifyStroke) = ProLiquifyRecord(
        id(1), id(2), ProMaskSourceRef("b".repeat(64), 504L, size), strokes.toList()
    )

    private fun at(warp: ProLiquifyWarp, x: Double, y: Double) = DoubleArray(2).also { warp.map(x, y, it) }

    private fun id(n: Int) = "90000000-0000-4000-8000-" + n.toString().padStart(12, '0')
}
