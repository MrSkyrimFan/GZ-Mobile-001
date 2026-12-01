package com.greenezone.gzphotoeditor.editor

import java.util.Base64
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ProSubjectNativeCoverageTest {
    @Test
    fun nativeRunWireKeepsFullSizeCoverageAndRejectsCorruptRows() {
        val size = ProPixelSize(1_600, 1_200)
        val coverage = ByteArray(size.pixelCount.toInt()) { index ->
            when (index % size.width) {
                in 0..559 -> 0
                560 -> 109.toByte()
                else -> 255.toByte()
            }
        }
        val packed = ProSubjectNativeWire.encode(size, coverage)
        ProSubjectNativeWire.validate(size, packed)
        assertArrayEquals(coverage, ProSubjectNativeWire.decode(size, packed))

        val row = ProPixelSize(4, 1)
        fun packedBytes(vararg values: Int): String =
            Base64.getEncoder().encodeToString(ByteArray(values.size) { values[it].toByte() })
        assertThrows(IllegalArgumentException::class.java) {
            ProSubjectNativeWire.validate(row, packedBytes(0, 5, 100))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProSubjectNativeWire.validate(row, packedBytes(0, 2, 100, 0, 2, 100))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProSubjectNativeWire.validate(row, packedBytes(0, 4, 100, 0, 1, 101))
        }
    }

    @Test
    fun nativeRunWireRejectsPlanesBeyondTheSampleOrPackedByteLimit() {
        val highEntropy = ProPixelSize(1_600, 1_200)
        var rows = 0
        assertThrows(CancellationException::class.java) {
            ProSubjectNativeWire.encode(highEntropy, ByteArray(highEntropy.pixelCount.toInt())) {
                if (++rows == 32) throw CancellationException("Stop packing the cutout")
            }
        }
        assertEquals(32, rows)
        assertThrows(IllegalArgumentException::class.java) {
            ProSubjectNativeWire.encode(highEntropy, ByteArray(highEntropy.pixelCount.toInt()) { it.toByte() })
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProSubjectNativeWire.validate(ProPixelSize(2_048, 2_048), "AAEA")
        }
    }

    @Test
    fun flatColorKeepsTheRoundedSpatialWeights() {
        val basis = basis(ProPixelSize(4, 4))
        val proxy = ProSubjectMask.restore(basis, ProPixelSize(2, 2), byteArrayOf(0, -1, 0, -1))
        val gray = 0xff808080.toInt()
        val lifted = ProSubjectNativeCoverage.lift(ProSubjectGuidance(basis), proxy, IntArray(4) { gray },
            readOriginalRow = { y, row -> row.fill(if (y == 0) 0x80808080.toInt() else gray) })

        // Horizontal tent weights left:right are 5:1, 5:3, 3:5, 1:5.
        // The differing alpha on row zero makes every range weight zero and exercises the spatial fallback.
        val row = byteArrayOf(43, 96, 159.toByte(), 213.toByte())
        assertArrayEquals(row + row + row + row, lifted)
    }

    @Test
    fun followsAnOriginalEdgeBeforeTheProxyBoundary() {
        val basis = basis(ProPixelSize(6, 6))
        val proxy = ProSubjectMask.restore(basis, ProPixelSize(2, 2), byteArrayOf(-1, 0, -1, 0))
        val black = 0xff000000.toInt()
        val white = 0xffffffff.toInt()
        val lifted = ProSubjectNativeCoverage.lift(ProSubjectGuidance(basis), proxy,
            intArrayOf(black, white, black, white), readOriginalRow = { _, row ->
                row.fill(white)
                row.fill(black, toIndex = 2)
            })

        // The proxy boundary would be at x=3. The original changes at x=2.
        // The opposite-color taps have range weight zero.
        for (y in 0 until 6) assertArrayEquals(byteArrayOf(-1, -1, 0, 0, 0, 0),
            lifted.copyOfRange(y * 6, (y + 1) * 6))
    }

    @Test
    fun nativeAnchorsKeepAnOriginalStrandWithoutMultiplyingSourceAlpha() {
        val size = ProPixelSize(12, 8)
        val basis = basis(size)
        val proxy = ProSubjectMask.restore(basis, ProPixelSize(3, 2), ByteArray(6))
        val guidance = ProSubjectGuidance(basis, listOf(
            hint(1, ProSubjectHintKind.REMOVE, size, 6, 3),
            hint(2, ProSubjectHintKind.KEEP, size, 6, 3),
            hint(3, ProSubjectHintKind.KEEP, size, 7, 3)
        ))
        val white = 0xffffffff.toInt()
        val lifted = ProSubjectNativeCoverage.lift(guidance, proxy, IntArray(6) { white },
            readOriginalRow = { y, row ->
                row.fill(white)
                if (y == 3) {
                    row[6] = 0x80703010.toInt()
                    row[7] = 0x00703010
                }
            })

        // Only the newer Keep on the one-pixel translucent strand can override all-zero proxy coverage.
        // The adjacent Keep still cannot reveal zero source alpha. The renderer will retain alpha 128.
        val expected = ByteArray(96).also { it[3 * 12 + 6] = -1 }
        assertArrayEquals(expected, lifted)
    }

    @Test
    fun cancelsAfterReadingTheCurrentRow() {
        val basis = basis(ProPixelSize(4, 4))
        val proxy = ProSubjectMask.restore(basis, ProPixelSize(2, 2), ByteArray(4))
        val rows = mutableListOf<Int>()
        assertThrows(CancellationException::class.java) {
            ProSubjectNativeCoverage.lift(ProSubjectGuidance(basis), proxy, IntArray(4),
                readOriginalRow = { y, row ->
                    rows.add(y)
                    row.fill(0xff000000.toInt())
                },
                checkActive = { if (rows.isNotEmpty()) throw CancellationException() }
            )
        }
        assertEquals(listOf(0), rows)
    }

    @Test
    fun mapsTheFinalColumnAtTheMaximumNativeEdge() {
        val basis = basis(ProPixelSize(2048, 1))
        val size = ProPixelSize(768, 1)
        val proxy = ProSubjectMask.restore(basis, size, ByteArray(size.width) { 73 })
        val gray = 0xff808080.toInt()
        val lifted = ProSubjectNativeCoverage.lift(ProSubjectGuidance(basis), proxy, IntArray(size.width) { gray },
            readOriginalRow = { _, row -> row.fill(gray) })
        assertArrayEquals(ByteArray(2048) { 73 }, lifted)
    }

    @Test
    fun rejectsOversizedForeignOrIncompleteInputsBeforeReadingTheSource() {
        val original = basis(ProPixelSize(4, 4))
        val proxy = ProSubjectMask.restore(original, ProPixelSize(2, 2), ByteArray(4))
        val unread: (Int, IntArray) -> Unit = { _, _ -> error("Invalid input reached the original reader.") }
        val foreign = original.copy(placementId = "other")
        assertThrows(IllegalArgumentException::class.java) {
            ProSubjectNativeCoverage.lift(ProSubjectGuidance(foreign), proxy, IntArray(4), unread)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProSubjectNativeCoverage.lift(ProSubjectGuidance(original), proxy, IntArray(3), unread)
        }

        val tooLarge = basis(ProPixelSize(2048, 1536))
        val largeProxy = ProSubjectMask.restore(tooLarge, ProPixelSize(4, 3), ByteArray(12))
        assertThrows(IllegalArgumentException::class.java) {
            ProSubjectNativeCoverage.lift(ProSubjectGuidance(tooLarge), largeProxy, IntArray(12), unread)
        }
        val tooWide = basis(ProPixelSize(2049, 16))
        val wideProxy = ProSubjectMask.restore(tooWide, ProPixelSize(256, 2), ByteArray(512))
        assertThrows(IllegalArgumentException::class.java) {
            ProSubjectNativeCoverage.lift(ProSubjectGuidance(tooWide), wideProxy, IntArray(512), unread)
        }
    }

    private fun basis(size: ProPixelSize) = ProSubjectBasis(
        "00000000-0000-0000-0000-000000000100", "source-position", ProMaskSourceRef("a".repeat(64), 64, size)
    )

    private fun hint(id: Int, kind: ProSubjectHintKind, size: ProPixelSize, x: Int, y: Int) = ProSubjectHint(
        "00000000-0000-0000-0000-" + id.toString().padStart(12, '0'), kind,
        listOf(ProMaskPoint((x + .5f) / size.width, (y + .5f) / size.height)), .01f
    )
}
