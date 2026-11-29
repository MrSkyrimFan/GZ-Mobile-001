package com.greenezone.gzphotoeditor.editor

import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ProSubjectDefringeTest {
    @Test
    fun cleansOnlySoftCoveredPixelsAndPreservesStraightAlpha() {
        val source = intArrayOf(0xff00ff00.toInt(), 0x80ff00ff.toInt(), 0xffff00ff.toInt(),
            0x00ff00ff, 0xffff00ff.toInt(), 0xff0000ff.toInt())
        val matte = byteArrayOf(-1, 64, -128, 40, 0, -1)
        val after = ProSubjectDefringeKernel.clean(6, 1, source, matte, ProSubjectDefringe(2, 100))
        assertArrayEquals(intArrayOf(source[0], 0x8000ff00.toInt(), 0xff01fe01.toInt(), source[3], source[4], source[5]),
            requireNotNull(after))
        assertEquals(0x80ff00ff.toInt(), source[1])
        assertEquals(64, matte[1].toInt())
        val half = ProSubjectDefringeKernel.clean(6, 1, source, matte, ProSubjectDefringe(1, 50))
        assertEquals(0x80808080.toInt(), requireNotNull(half)[1])
        assertEquals(source[2], half[2])
    }

    @Test
    fun usesARealCircularDistanceAndSkipsTranslucentDonors() {
        val original = 0xff909090.toInt()
        val red = 0xffff0000.toInt()
        val blue = 0xff0000ff.toInt()
        val source = IntArray(5 * 3) { original }
        val matte = ByteArray(source.size)
        val target = 7
        source[1] = red
        source[3] = blue
        source[6] = 0x7f00ff00
        matte[1] = -1
        matte[3] = -1
        matte[6] = -1
        matte[target] = 80
        assertNull(ProSubjectDefringeKernel.clean(5, 3, source, matte, ProSubjectDefringe(1)))
        val output = requireNotNull(ProSubjectDefringeKernel.clean(5, 3, source, matte, ProSubjectDefringe(2)))
        assertEquals(red, output[target])
        assertEquals(source[6], output[6])
        assertEquals(blue, output[3])
    }

    @Test
    fun validatesDimensionsSettingsAndCancelsWithoutChangingTheInput() {
        assertThrows(IllegalArgumentException::class.java) { ProSubjectDefringe(7) }
        assertThrows(IllegalArgumentException::class.java) { ProSubjectDefringe(1, 0) }
        assertThrows(IllegalArgumentException::class.java) {
            ProSubjectDefringeKernel.clean(768, 768, IntArray(1), ByteArray(1), ProSubjectDefringe())
        }
        val source = intArrayOf(0xffff0000.toInt(), 0xff00ff00.toInt(),
            0xffff0000.toInt(), 0xff00ff00.toInt())
        val matte = byteArrayOf(128.toByte(), -1, 128.toByte(), -1)
        var checkpoints = 0
        assertThrows(CancellationException::class.java) {
            ProSubjectDefringeKernel.clean(2, 2, source, matte, ProSubjectDefringe()) {
                if (++checkpoints == 5) throw CancellationException()
            }
        }
        assertArrayEquals(intArrayOf(0xffff0000.toInt(), 0xff00ff00.toInt(),
            0xffff0000.toInt(), 0xff00ff00.toInt()), source)
        assertArrayEquals(byteArrayOf(128.toByte(), -1, 128.toByte(), -1), matte)
    }
}
