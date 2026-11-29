package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularPrecisionSourceTest {
    @Test fun bindsTheVerifiedFrameToEveryByteThroughEof() {
        val source = TrackingSource(original)
        val opened = RegularPrecisionSource.open(source)
        assertEquals(originalIdentity, opened.identity)
        assertEquals(PrecisionPng16.Info(1, 1, true, 0), opened.frame.info)
        assertEquals(original.size, source.bytesRead)
        assertEquals(1, source.eofReads)
        assertFalse(source.closed)
        assertEquals(0x808000ff.toInt(), opened.frame.displayProxy(1, 0f).straightArgb.single())

        TrackingSource(original).use { identical ->
            val reopened = RegularPrecisionSource.open(identical, expected = opened.identity)
            assertEquals(opened.identity, reopened.identity)
            assertEquals(opened.frame.info, reopened.frame.info)
            assertFalse(identical.closed)
        }
    }

    @Test fun sameDimensionsAndLengthCannotSubstituteForTheOpenedBytes() {
        for ((replacement, digest) in listOf(
            changedPixel to "551d631514d5cb7bfb4a6ab0e8217facc5aabc563cc4775f6a07bf6d5db74e3d",
            changedIntent to "3e376992a0a533c1943782604c91b7f2aeb22a09cea7bc111d3d98a81e28fb08"
        )) {
            val expected = originalIdentity.copy(sha256 = digest)
            assertEquals(expected, RegularPrecisionSource.open(replacement.inputStream()).identity)
            val changed = TrackingSource(replacement)
            assertThrows(RegularPrecisionSource.SourceChanged::class.java) {
                RegularPrecisionSource.open(changed, expected = originalIdentity)
            }
            assertEquals(original.size, changed.bytesRead)
            assertEquals(1, changed.eofReads)
            assertFalse(changed.closed)
        }
    }

    @Test fun invalidSourceCannotReturnAnIdentityForAPrefix() {
        val truncated = TrackingSource(original.copyOf(original.size - 1))
        val trailing = TrackingSource(original + byteArrayOf(0))
        for (invalid in listOf(truncated, trailing)) {
            assertThrows(IOException::class.java) { RegularPrecisionSource.open(invalid) }
            assertFalse(invalid.closed)
        }
        assertTrue(truncated.eofReads > 0)
        assertEquals(original.size + 1, trailing.bytesRead)
    }

    @Test fun cancellationAfterEofPreventsPublishingTheOpenedFrame() {
        val source = TrackingSource(original)
        val canceled = CancellationException("Owner changed during precision Open")
        val actual = assertThrows(CancellationException::class.java) {
            RegularPrecisionSource.open(source) {
                if (source.eofReads > 0) throw canceled
            }
        }
        assertSame(canceled, actual)
        assertEquals(original.size, source.bytesRead)
        assertFalse(source.closed)
    }

    @Test fun rejectsMalformedIdentityBeforeItCanBePersisted() {
        assertThrows(IllegalArgumentException::class.java) {
            originalIdentity.copy(sha256 = originalIdentity.sha256.uppercase())
        }
        assertThrows(IllegalArgumentException::class.java) {
            originalIdentity.copy(byteLength = PrecisionPng16.MAX_SOURCE_BYTES.toLong() + 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            originalIdentity.copy(width = PrecisionPng16.MAX_EDGE + 1)
        }
    }

    private class TrackingSource(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var bytesRead = 0
            private set
        var eofReads = 0
            private set
        var closed = false
            private set

        override fun read(): Int = super.read().also { result ->
            if (result == -1) eofReads++ else bytesRead++
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            super.read(buffer, offset, minOf(3, length)).also { result ->
                if (result == -1) eofReads++ else bytesRead += result
            }

        override fun close() {
            closed = true
            super.close()
        }
    }

    private val originalIdentity = RegularPrecisionSource.Identity(
        "d5650d3ef0d69528ac1689159952e641372059c5a5e463dbc91d2d469ddd0ed4", 90, 1, 1
    )

    // Independently encoded 1×1 RGBA16, stored deflate. Each replacement is also 90 bytes.
    private val original = hex(
        "89504e470d0a1a0a0000000d49484452000000010000000110060000004f8518ca" +
            "000000017352474200aece1ce900000014494441547801010900f6ff0080000001ffff80010c080301" +
            "0571631c0000000049454e44ae426082"
    )
    private val changedPixel = hex(
        "89504e470d0a1a0a0000000d49484452000000010000000110060000004f8518ca" +
            "000000017352474200aece1ce900000014494441547801010900f6ff0080010001ffff80010c0f0302" +
            "58b9fbe30000000049454e44ae426082"
    )
    private val changedIntent = hex(
        "89504e470d0a1a0a0000000d49484452000000010000000110060000004f8518ca" +
            "000000017352474201d9c92c7f00000014494441547801010900f6ff0080000001ffff80010c080301" +
            "0571631c0000000049454e44ae426082"
    )

    private fun hex(value: String): ByteArray =
        value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
