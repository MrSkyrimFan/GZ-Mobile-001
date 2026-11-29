package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test

class ProLiquifyDirectionalWarpTest {
    private val size = ProPixelSize(96, 64)
    private val source = ProMaskSourceRef("a".repeat(64), 512L, size)
    private val center = ProMaskPoint(.5f, .5f)

    @Test
    fun oneMatchedStepReversesOnlyTheRequestedPhysicalDirection() {
        val push = ProLiquifyWarp.create(record(direction(3, ProLiquifyMode.PUSH)))
        val pull = ProLiquifyWarp.create(record(direction(4, ProLiquifyMode.PULL)))
        val output = DoubleArray(2)
        // 1.5 physical px at 75% strength, in a 96 px-wide source. Because
        // the center lands on a mesh node, interpolation adds no drift.
        push.map(.5, .5, output)
        assertArrayEquals(doubleArrayOf(.5 - 1.125 / 96.0, .5), output, .0000001)
        pull.map(.5, .5, output)
        assertArrayEquals(doubleArrayOf(.5 + 1.125 / 96.0, .5), output, .0000001)
        assertTrue(push.lastStrokeChanged)
        assertTrue(pull.lastStrokeChanged)
        pull.map(.22, .15, output)
        assertArrayEquals(doubleArrayOf(.22, .15), output, 0.0)
    }

    @Test
    fun freezePreventsTheWholePullAndThawRestoresItsExactAuthoredDisplacement() {
        val freeze = ProLiquifyStroke(id(5), .22f, 100, listOf(center), ProLiquifyMode.FREEZE)
        val thaw = ProLiquifyStroke(id(6), .22f, 100, listOf(center), ProLiquifyMode.THAW)
        val pull = direction(4, ProLiquifyMode.PULL)
        val output = DoubleArray(2)
        val protected = ProLiquifyWarp.create(record(freeze, pull))
        assertFalse(protected.lastStrokeChanged)
        assertEquals(1.0, protected.frozenCoverage(.5, .5), 0.0)
        protected.map(.5, .5, output)
        assertArrayEquals(doubleArrayOf(.5, .5), output, 0.0)
        val released = ProLiquifyWarp.create(record(freeze, thaw, pull))
        assertTrue(released.lastStrokeChanged)
        assertEquals(0.0, released.frozenCoverage(.5, .5), 0.0)
        released.map(.5, .5, output)
        assertArrayEquals(doubleArrayOf(.5 + 1.125 / 96.0, .5), output, .0000001)
    }

    @Test
    fun removalTargetsTheExactStrokeOwnerAndKeepsOrderedMaterialRecords() {
        val first = direction(3, ProLiquifyMode.PULL)
        val identicalNeighbor = direction(4, ProLiquifyMode.PULL)
        val laterFreeze = ProLiquifyStroke(id(5), .22f, 100, listOf(center), ProLiquifyMode.FREEZE)
        val material = ProMaterialRetexture(period = 12, relief = 80)
            .addStroke(listOf(center), .2f, paints = true)
        val original = ProLiquifyRecord(id(1), id(2), source, listOf(first, identicalNeighbor, laterFreeze), material)
        val staleCopy = direction(3, ProLiquifyMode.PULL)
        assertEquals(first, staleCopy)
        assertThrows(IllegalArgumentException::class.java) { original.withoutStroke(staleCopy) }
        val revised = requireNotNull(original.withoutStroke(first))
        assertEquals(listOf(identicalNeighbor, laterFreeze), revised.strokes)
        assertSame(identicalNeighbor, revised.strokes.first())
        assertSame(laterFreeze, revised.strokes.last())
        assertSame(material, revised.material)
        assertSame(source, revised.source)
        assertEquals(original.placementId, revised.placementId)
        assertEquals(original.layerId, revised.layerId)
        assertEquals(listOf(first, identicalNeighbor, laterFreeze), original.strokes)
        val final = requireNotNull(requireNotNull(revised.withoutStroke(identicalNeighbor)).withoutStroke(laterFreeze))
        assertTrue(final.strokes.isEmpty())
        assertSame(material, final.material)
        assertNull(record(first).withoutStroke(first))
    }

    private fun direction(n: Int, mode: ProLiquifyMode) = ProLiquifyStroke(
        id(n), .2f, 75, listOf(ProMaskPoint(.484375f, .5f), center), mode
    )

    private fun record(vararg strokes: ProLiquifyStroke) = ProLiquifyRecord(id(1), id(2), source, strokes.toList())

    private fun id(n: Int) = "42da0000-0000-4000-8000-" + n.toString().padStart(12, '0')
}
