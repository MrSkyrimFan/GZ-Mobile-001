package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ProLocalGrainTest {
    @Test fun canonicalSeedHasIndependentSignedPixelWitnessesAndSymmetricBounds() {
        assertEquals(SEED, ProLocalGrain.seedFor(ID))
        val seed = ProLocalGrain.decodeSeed(SEED)
        val samples = listOf(0 to 0, 1 to 0, 0 to 1, 31 to 32, 32 to 31, 32 to 33)
        val expected = listOf(12, 19, -18, -2, -13, 5)
        assertEquals(expected, samples.map { (x, y) ->
            ((ProLocalGrain.pixel(PARTIAL, x, y, seed, 100, 255) ushr 16) and 255) - 128
        })
        assertEquals(0x808c6c4cu.toInt(), ProLocalGrain.pixel(PARTIAL, 0, 0, seed, 100, 255))
        assertEquals(0x806e4e2eu.toInt(), ProLocalGrain.pixel(PARTIAL, 0, 1, seed, 100, 255))
        assertEquals(0x80836343u.toInt(), ProLocalGrain.pixel(PARTIAL, 0, 0, seed, 47, 153))
    }

    @Test fun coverageZeroAlphaAndSaturatedEndpointsRemainBitExact() {
        val seed = ProLocalGrain.decodeSeed(SEED)
        assertEquals(PARTIAL, ProLocalGrain.pixel(PARTIAL, 0, 0, seed, 100, 0))
        val hidden = 0x00aa4422
        assertEquals(hidden, ProLocalGrain.pixel(hidden, 0, 0, seed, 100, 255))
        assertEquals(0xff000000u.toInt(), ProLocalGrain.pixel(0xff000000u.toInt(), 1, 0, seed, 100, 255))
        assertEquals(0xffffffffu.toInt(), ProLocalGrain.pixel(0xffffffffu.toInt(), 1, 0, seed, 100, 255))
        assertEquals(0xffbfffc4u.toInt(), ProLocalGrain.pixel(0xffbefec3u.toInt(), 1, 0, seed, 100, 255))
    }

    @Test fun nativeCoordinatesDoNotDependOnTileOrEvaluationOrder() {
        val seed = ProLocalGrain.decodeSeed(SEED)
        val width = 73
        val height = 65
        val direct = IntArray(width * height) { index ->
            ProLocalGrain.pixel(PARTIAL, index % width, index / width, seed, 100, 255)
        }
        val tiled = IntArray(direct.size)
        for (row in (0 until height).reversed()) {
            for (column in (0 until width).reversed()) {
                tiled[row * width + column] = ProLocalGrain.pixel(PARTIAL, column, row, seed, 100, 255)
            }
        }
        assertArrayEquals(direct, tiled)
        assertNotEquals(direct[0], direct[1])
    }

    @Test fun durableSeedSurvivesSourceBoundStrengthEditsAndFreshDuplicateOperationId() {
        val cover = ProMaskStroke(listOf(ProMaskPoint(.5f, .5f)), .1f, 255)
        val stroke = ProLocalToneStroke(ID, ProLocalToneKind.GRAIN, 100, cover)
        val duplicate = stroke.copy(id = "22222222-2222-4222-8222-222222222222")
        val revised = stroke.copy(strength = 50)
        assertNotEquals(stroke.id, duplicate.id)
        assertEquals(SEED, stroke.grainSeed)
        assertEquals(stroke.grainSeed, duplicate.grainSeed)
        assertEquals(stroke.grainSeed, revised.grainSeed)
        assertEquals(ProLocalGrain.seedFor(duplicate.id), ProLocalToneStroke(
            duplicate.id, ProLocalToneKind.GRAIN, 100, cover
        ).grainSeed)
        // A Duplicate keeps the original seed; separately authored strokes get their own seed.
        assertNotEquals(ProLocalGrain.seedFor(duplicate.id), duplicate.grainSeed)
        assertThrows(IllegalArgumentException::class.java) { stroke.copy(grainSeed = null) }
        assertThrows(IllegalArgumentException::class.java) { stroke.copy(grainSeed = "000000000000000G") }
        assertThrows(IllegalArgumentException::class.java) {
            ProLocalToneStroke(ID, ProLocalToneKind.BLUR, 100, cover, grainSeed = SEED)
        }
        assertNull(ProLocalToneStroke(ID, ProLocalToneKind.DODGE, 100, cover).grainSeed)
    }

    private companion object {
        const val ID = "11111111-1111-4111-8111-111111111111"
        const val SEED = "9000000000005000"
        val PARTIAL = 0x80806040u.toInt()
    }
}
