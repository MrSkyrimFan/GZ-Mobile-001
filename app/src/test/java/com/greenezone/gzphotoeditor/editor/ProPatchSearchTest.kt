package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test

class ProPatchSearchTest {
    @Test fun scoresOnlyKnownBoundaryAndFindsTheIndependentTextureDonor() {
        val width = 112
        val height = 86
        val target = ProCloneRegion(24, 31, 14, 10)
        val pixels = IntArray(width * height) { i -> -0x1000000 or
            ((i * 0x6d2b79f5 xor (i shl 9)) and 0xffffff) }
        val donorX = 52
        val donorY = 4
        for (y in target.top - 3 until target.top + target.height + 3) {
            for (x in target.left - 3 until target.left + target.width + 3) {
                pixels[(y + donorY) * width + x + donorX] = pixels[y * width + x]
            }
        }
        for (y in target.top until target.top + target.height) {
            for (x in target.left until target.left + target.width) pixels[y * width + x] = 0xffff00ff.toInt()
        }
        val original = pixels.copyOf()
        assertEquals(ProPatchSearch.Offset(donorX, donorY),
            ProPatchSearch.find(pixels, width, height, target, 60))
        assertArrayEquals(original, pixels)
    }

    @Test fun refusesAbsentContextAndHonorsCancellationBeforeAnyPublication() {
        val pixels = IntArray(80 * 80) { 0xff224466.toInt() }
        assertNull(ProPatchSearch.find(pixels, 80, 80, ProCloneRegion(0, 0, 80, 80)))
        assertNull(ProPatchSearch.find(IntArray(80 * 80), 80, 80, ProCloneRegion(24, 24, 10, 10)))
        val stopped = java.util.concurrent.CancellationException("test")
        val thrown = assertThrows(java.util.concurrent.CancellationException::class.java) {
            ProPatchSearch.find(pixels, 80, 80, ProCloneRegion(24, 24, 10, 10)) { throw stopped }
        }
        assertSame(stopped, thrown)
    }
}
