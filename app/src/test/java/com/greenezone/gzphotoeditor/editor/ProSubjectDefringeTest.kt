package com.greenezone.gzphotoeditor.editor

import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
    fun nativeBandsSeeBothSidesOfTwoSeamsWithBoundedScratch() {
        val size = ProPixelSize(2048, 200)
        val green = 0xff00ff00.toInt()
        val blue = 0xff0000ff.toInt()
        val fringe = 0xffff00ff.toInt()
        val translucent = 0x80ff00ff.toInt()
        fun pixel(x: Int, y: Int) = y * size.width + x
        // Each entry is the straight original and its selection coverage.
        val fixture = mapOf(
            pixel(128, 63) to (translucent to 64),
            pixel(128, 64) to (green to 255),
            pixel(384, 64) to (fringe to 64),
            pixel(384, 63) to (blue to 255),
            pixel(385, 64) to (0x7f00ff00 to 255),
            pixel(640, 127) to (translucent to 192),
            pixel(639, 128) to (green to 255),
            pixel(641, 128) to (blue to 255),
            pixel(896, 128) to (fringe to 64),
            pixel(896, 127) to (green to 255),
            pixel(896, 129) to (blue to 255),
            pixel(1200, 128) to (fringe to 64),
            pixel(1200, 122) to (blue to 255),
            pixel(1500, 128) to (fringe to 64),
            pixel(1500, 121) to (blue to 255)
        )
        val reads = mutableListOf<Pair<Int, Int>>()
        val written = mutableListOf<Int>()
        val changed = mutableMapOf<Int, Int>()
        var firstSource: IntArray? = null
        var firstMatte: ByteArray? = null
        var firstCleaned: IntArray? = null
        ProSubjectDefringeKernel.cleanBanded(size, ProSubjectDefringe(6),
            readBand = { top, rows, source, matte ->
                assertEquals(2048 * 76, source.size)
                assertEquals(source.size, matte.size)
                assertSame(firstSource ?: source.also { firstSource = it }, source)
                assertSame(firstMatte ?: matte.also { firstMatte = it }, matte)
                reads += top to rows
                source.fill(0, toIndex = rows * size.width)
                matte.fill(0, toIndex = rows * size.width)
                val start = top * size.width
                val end = start + rows * size.width
                for ((at, value) in fixture) {
                    if (at in start until end) {
                        source[at - start] = value.first
                        matte[at - start] = value.second.toByte()
                    }
                }
            },
            writeBand = { top, rows, offset, source, cleaned ->
                assertEquals(source.size, cleaned.size)
                assertSame(firstCleaned ?: cleaned.also { firstCleaned = it }, cleaned)
                written += top
                for (local in 0 until rows * size.width) {
                    val at = top * size.width + local
                    val before = source[offset + local]
                    assertEquals(fixture[at]?.first ?: 0, before)
                    if (cleaned[offset + local] != before) changed[at] = cleaned[offset + local]
                }
            }
        )

        assertEquals(listOf(0 to 70, 58 to 76, 122 to 76, 186 to 14), reads)
        assertEquals(listOf(0, 64, 128), written)
        assertEquals(mapOf(
            pixel(128, 63) to 0x8000ff00.toInt(),  // Donor below the first seam. Source alpha stays 128.
            pixel(384, 64) to blue,               // Donor above the seam. The adjacent alpha-127 donor is ineligible.
            pixel(640, 127) to 0x80817e81.toInt(), // Left wins a tie. Coverage 192 gives green weight 126/255.
            pixel(896, 128) to green,             // Top wins an equal-distance tie across the second seam.
            pixel(1200, 128) to blue              // A radius-six donor at the outer halo boundary remains eligible.
        ), changed)
    }

    @Test
    fun nativeBandsStopAfterTheCurrentWriteAndSkipUnchangedOutput() {
        val size = ProPixelSize(1200, 300)
        var reads = 0
        var writes = 0
        val settings = ProSubjectDefringe(1)
        assertThrows(CancellationException::class.java) {
            ProSubjectDefringeKernel.cleanBanded(size, settings,
                readBand = { top, rows, source, matte ->
                    assertEquals(0, top)
                    reads++
                    source.fill(0xffff00ff.toInt(), toIndex = rows * size.width)
                    matte.fill(64, toIndex = rows * size.width)
                    source[1] = 0xff00ff00.toInt()
                    matte[1] = -1
                },
                writeBand = { _, _, _, _, _ -> writes++ },
                checkActive = { if (writes > 0) throw CancellationException() }
            )
        }
        assertEquals(1, reads)
        assertEquals(1, writes)

        ProSubjectDefringeKernel.cleanBanded(size, settings,
            readBand = { _, rows, source, matte ->
                source.fill(0xff00ff00.toInt(), toIndex = rows * size.width)
                matte.fill(-1, toIndex = rows * size.width)
            },
            writeBand = { _, _, _, _, _ -> error("An unchanged band requested an output write.") }
        )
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
