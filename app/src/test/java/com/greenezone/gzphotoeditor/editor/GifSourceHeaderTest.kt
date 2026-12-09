package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.InputStream
import org.junit.Assert.*
import org.junit.Test

class GifSourceHeaderTest {
    @Test fun allSupportedCompressionHeadersPreserveMetadataAndIndexedBytes() {
        for (minimum in 2..8) {
            val fixture = literalFrames(minimum)
            val original = fixture.bytes.copyOf()
            val expected = GifVideoClip("content://fixture/header-" + minimum, 120,
                width = 2, height = 2, sourceTimesMs = listOf(0L, 30L), isGif = true, loopCount = 2)
            val actual = GifSourceMetadata.read(fixture.bytes.inputStream(), expected.uri)
            assertEquals(expected, actual)
            assertEquals(listOf(30, 90), GifVideoMath.frameDelaysMs(actual))
            assertEquals(listOf(0L, 30L), GifVideoMath.frameTimesMs(actual))
            assertEquals(50, GifSourceMetadata.decoderTime(0))
            assertEquals(150, GifSourceMetadata.decoderTime(1))
            assertEquals(listOf(minimum, minimum), fixture.codeOffsets.map { fixture.bytes[it].toInt() and 255 })
            // The private decoder view changes only the two explicit hold words to 100 ms.
            // Palette, controls, image descriptors, compression bytes and repeat count stay exact.
            val normalized = original.copyOf()
            fixture.delayOffsets.forEach { offset ->
                normalized[offset] = 10
                normalized[offset + 1] = 0
            }
            assertArrayEquals(normalized,
                GifSourceMetadata.indexedStream(fixture.bytes.inputStream()).use { it.readBytes() })
            assertArrayEquals(normalized,
                GifSourceMetadata.indexedStream(fixture.bytes.inputStream()).use(::readOneByteAtATime))
            assertArrayEquals(original, fixture.bytes)
        }
    }

    @Test fun invalidFirstFrameCompressionHeadersAreRejected() = rejectInvalidHeader(frame = 0)

    @Test fun invalidLaterFrameCompressionHeadersAreRejected() = rejectInvalidHeader(frame = 1)

    private fun rejectInvalidHeader(frame: Int) {
        val fixture = literalFrames(2)
        val original = fixture.bytes.copyOf()
        val offset = fixture.codeOffsets[frame]
        assertEquals(2, original[offset].toInt() and 255)
        for (invalid in (0..255).filterNot { it in 2..8 }) {
            val malformed = original.copyOf().also { it[offset] = invalid.toByte() }
            assertEquals(listOf(offset), malformed.indices.filter { malformed[it] != original[it] })
            val preserved = malformed.copyOf()
            val label = "Frame " + frame + ", compression header " + invalid
            fun rejected(action: () -> Unit) {
                val failure = runCatching(action).exceptionOrNull()
                assertTrue(label, failure is IllegalArgumentException)
                assertEquals("A GIF frame has an invalid compression header.", failure?.message)
                assertArrayEquals(preserved, malformed)
            }
            rejected { GifSourceMetadata.read(malformed.inputStream(), "content://fixture/invalid-header") }
            // Creating the lazy decoder stream is insufficient; consume it through the bad frame.
            rejected { GifSourceMetadata.indexedStream(malformed.inputStream()).use { it.readBytes() } }
            rejected { GifSourceMetadata.indexedStream(malformed.inputStream()).use(::readOneByteAtATime) }
        }
        assertArrayEquals(original, fixture.bytes)
    }

    private fun readOneByteAtATime(input: InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        while (true) {
            val byte = input.read()
            if (byte < 0) return output.toByteArray()
            output.write(byte)
        }
    }

    private data class LiteralGif(
        val bytes: ByteArray, val codeOffsets: List<Int>, val delayOffsets: List<Int>
    )

    private fun literalFrames(minimum: Int): LiteralGif {
        require(minimum in 2..8)
        val output = ByteArrayOutputStream()
        fun word(value: Int) {
            output.write(value and 255)
            output.write(value ushr 8)
        }
        output.write("GIF89a".toByteArray(Charsets.US_ASCII))
        word(2); word(2)
        output.write(128 or (minimum - 1))
        output.write(0); output.write(0)
        val colors = 1 shl minimum
        repeat(colors) { index ->
            output.write(if (index == 0) 255 else 0)
            output.write(0)
            output.write(if (index == colors - 1) 255 else 0)
        }
        output.write(byteArrayOf(0x21, 0xff.toByte(), 11))
        output.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        output.write(byteArrayOf(3, 1, 2, 0, 0))
        val codeOffsets = mutableListOf<Int>()
        val delayOffsets = mutableListOf<Int>()
        val frames = listOf(intArrayOf(0, colors - 1, colors - 1, 0),
            intArrayOf(colors - 1, 0, 0, colors - 1))
        for ((index, pixels) in frames.withIndex()) {
            output.write(byteArrayOf(0x21, 0xf9.toByte(), 4, (if (index == 0) 4 else 8).toByte()))
            delayOffsets += output.size()
            word(if (index == 0) 3 else 9)
            output.write(0); output.write(0)
            output.write(0x2c)
            word(0); word(0); word(2); word(2)
            output.write(0)
            codeOffsets += output.size()
            output.write(minimum)

            // GIF89a Appendix F: clear before each literal, then end. Each clear resets
            // the table, so every code has the independent fixed width minimum+1.
            val compressed = ByteArrayOutputStream()
            var pending = 0
            var bits = 0
            fun code(value: Int) {
                pending = pending or (value shl bits)
                bits += minimum + 1
                while (bits >= 8) {
                    compressed.write(pending and 255)
                    pending = pending ushr 8
                    bits -= 8
                }
            }
            val clear = 1 shl minimum
            pixels.forEach { pixel -> code(clear); code(pixel) }
            code(clear + 1)
            if (bits > 0) compressed.write(pending and 255)
            val payload = compressed.toByteArray()
            require(payload.size in 1..255)
            output.write(payload.size)
            output.write(payload)
            output.write(0)
        }
        output.write(0x3b)
        return LiteralGif(output.toByteArray(), codeOffsets, delayOffsets)
    }
}
