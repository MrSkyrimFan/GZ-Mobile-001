package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class GifLzwSourceTest {
    @Test fun fixedCodeWidthAndClearVectorsPreserveEveryIndexedByte() {
        // Explicit GIF89a Appendix F vectors, independently decoded outside this parser.
        // Each compressed byte is its own sub-block; codes straddle those boundaries.
        val vectors = listOf(
            Frame(4, payload = hex("443405")),     // indices 0,1,2,3; grows from 3 to 4 bits
            Frame(4, payload = hex("88a600")),     // same indices, without an initial Clear
            Frame(6, payload = hex("845f")),       // 0, next, next: six zero indices
            Frame(5, payload = hex("44348402")),   // indices 0,1,2,3,0; Clear after growth
            Frame(3, payload = hex("4454"))        // EOI immediately after width growth
        )
        verify(fixture(vectors, chunkSize = 1))
    }

    @Test fun fullDictionaryMayFreezeOrClearAfterAllWidthTransitions() {
        val codes = fullTableCodes()
        val payload = pack(codes)
        assertEquals(5636, payload.size)
        assertEquals("d79578514d018dfefbd44c328355b34df6fc554699759f12504c384177e7770c", sha(payload))
        // 4091 alternating literals, code 4095 = [1,0], then literal 0.
        val frozen = Frame(4094, payload = payload)
        val clearedPayload = pack(codes.dropLast(1) + listOf(4 to 12, 1 to 3, 5 to 3))
        assertEquals("8da3d428cba598b86b7cbca29b2b1e16274e12bbed4f37625e7eb738da7c9c74", sha(clearedPayload))
        val cleared = Frame(4095, payload = clearedPayload)
        verify(fixture(listOf(frozen, cleared)))
    }

    @Test fun malformedFirstAndLaterFramesCannotProduceMetadataOrIndexedBytes() {
        val good = Frame(4, payload = hex("443405"))
        val cases = listOf(
            "undefined after Clear" to Frame(4, payload = hex("3c417005")),
            "next without predecessor" to Frame(4, payload = pack(listOf(4 to 3, 6 to 3, 5 to 3))),
            "stale after Clear" to Frame(4, payload = pack(listOf(4 to 3, 0 to 3, 1 to 3, 4 to 3, 6 to 3, 5 to 3))),
            "early EOI" to Frame(4, payload = hex("4454")),
            "excess samples" to Frame(3, payload = hex("443405")),
            "missing EOI" to Frame(4, payload = hex("4434")),
            "truncated code" to Frame(4, payload = hex("44")),
            "outside local palette" to Frame(4, payload = hex("443405"), localColors = 2)
        )
        for ((label, invalid) in cases) for (frame in 0..1) {
            val frames = mutableListOf(good, good).also { it[frame] = invalid }
            reject(fixture(frames, chunkSize = 1), label + ", frame " + frame)
        }
    }

    @Test fun localPaletteExpiresAndUnknownPaletteKeepsItsExistingPolicy() {
        val four = Frame(4, payload = hex("443405"), localColors = 4)
        val zeros = Frame(6, payload = hex("845f"))
        verify(fixture(listOf(four, zeros), globalColors = 2, chunkSize = 1))
        reject(fixture(listOf(four, four.copy(localColors = 0)), globalColors = 2),
            "second frame must return to the two-entry global palette")
        verify(fixture(listOf(four.copy(localColors = 0), zeros), globalColors = 0))
    }

    @Test fun repeatedClearsAndPostEoiPaddingRemainByteExact() {
        val clears = pack(List(100) { 4 to 3 } + listOf(0 to 3, 5 to 3))
        verify(fixture(listOf(Frame(1, payload = clears),
            Frame(4, payload = hex("4434f5aa55"))), chunkSize = 1))
    }

    @Test fun cancellationStopsBeforeReadingTheNextFramePayload() {
        val sample = fixture(listOf(Frame(4, payload = hex("443405")),
            Frame(6, payload = hex("845f"))), chunkSize = 1)
        val original = sample.bytes.copyOf()
        for (mode in 0..2) {
            val input = PositionInput(sample.bytes)
            val cancelled = CancellationException("fixture cancelled")
            val boundary = sample.payloadOffsets[1]
            val checkActive = { if (input.position >= boundary) throw cancelled }
            val failure = runCatching {
                when (mode) {
                    0 -> GifSourceMetadata.read(input, URI, checkActive)
                    1 -> GifSourceMetadata.indexedStream(input, checkActive).use { it.readBytes() }
                    else -> GifSourceMetadata.indexedStream(input, checkActive).use(::bytewise)
                }
            }.exceptionOrNull()
            assertSame("Mode " + mode + " must retain the cancellation", cancelled, failure)
            assertEquals(boundary, input.position)
            assertArrayEquals(original, sample.bytes)
        }
    }

    @Test fun maximumCanvasCountsCompressedRunsWithoutExpandingPixels() {
        // 1+2+...+4091 = 8,370,186 samples. A saturated code 4095 adds 4091;
        // 2055 repetitions and code 29 (25 samples) reach exactly 4096*4096.
        val codes = mutableListOf(4 to 3, 0 to 3)
        for (code in 6..4095) {
            val ordinal = code - 4
            codes += code to literalWidth(ordinal)
        }
        repeat(2055) { codes += 4095 to 12 }
        codes += 29 to 12
        val payload = pack(codes + (5 to 12))
        assertEquals(8717, payload.size)
        assertEquals("5bd663b384302dfaf8491fc4b74612743a2b98f80729195374788f93580ebf42", sha(payload))
        verify(fixture(listOf(Frame(4096, height = 4096, payload = payload))))
        reject(fixture(listOf(Frame(4096, height = 4096,
            payload = pack(codes + listOf(0 to 12, 5 to 12))))), "one sample beyond the maximum canvas")
    }

    private data class Frame(
        val width: Int, val height: Int = 1, val payload: ByteArray, val localColors: Int = 0
    )

    private data class Fixture(
        val bytes: ByteArray, val width: Int, val height: Int,
        val holds: List<Int>, val delays: List<Int>, val payloadOffsets: List<Int>
    )

    private class PositionInput(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        val position: Int get() = pos
    }

    private fun fixture(frames: List<Frame>, globalColors: Int = 4, chunkSize: Int = 255): Fixture {
        require(globalColors in listOf(0, 2, 4) && chunkSize in 1..255)
        val output = ByteArrayOutputStream()
        fun word(value: Int) { output.write(value and 255); output.write(value ushr 8) }
        fun flags(colors: Int) = when (colors) { 0 -> 0; 2 -> 128; 4 -> 129; else -> error("palette") }
        fun palette(colors: Int) {
            val rgb = listOf(0xff0000, 0x0000ff, 0x00ff00, 0xffff00)
            repeat(colors) { index ->
                output.write(rgb[index] ushr 16); output.write(rgb[index] ushr 8); output.write(rgb[index])
            }
        }
        val width = frames.maxOf { it.width }; val height = frames.maxOf { it.height }
        output.write("GIF89a".toByteArray(Charsets.US_ASCII))
        word(width); word(height); output.write(flags(globalColors)); output.write(0); output.write(0)
        palette(globalColors)
        output.write(byteArrayOf(0x21, 0xff.toByte(), 11))
        output.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        output.write(byteArrayOf(3, 1, 2, 0, 0))
        val delays = mutableListOf<Int>()
        val payloadOffsets = mutableListOf<Int>()
        val holds = frames.indices.map { 30 + 20 * it }
        for ((index, frame) in frames.withIndex()) {
            output.write(byteArrayOf(0x21, 0xf9.toByte(), 4, 4))
            delays += output.size()
            word(holds[index] / 10); output.write(0); output.write(0)
            output.write(0x2c); word(0); word(0); word(frame.width); word(frame.height)
            output.write(flags(frame.localColors)); palette(frame.localColors)
            output.write(2)
            require(frame.payload.isNotEmpty())
            payloadOffsets += output.size() + 1
            var offset = 0
            while (offset < frame.payload.size) {
                val count = minOf(chunkSize, frame.payload.size - offset)
                output.write(count); output.write(frame.payload, offset, count)
                offset += count
            }
            output.write(0)
        }
        output.write(0x3b)
        return Fixture(output.toByteArray(), width, height, holds, delays, payloadOffsets)
    }

    private fun verify(sample: Fixture) {
        val original = sample.bytes.copyOf()
        val times = sample.holds.runningFold(0L) { total, hold -> total + hold }.dropLast(1)
        val expected = GifVideoClip(URI, sample.holds.sum().toLong(),
            width = sample.width, height = sample.height, sourceTimesMs = times, isGif = true, loopCount = 2)
        assertEquals(expected, GifSourceMetadata.read(sample.bytes.inputStream(), URI))
        assertEquals(sample.holds, GifVideoMath.frameDelaysMs(expected))
        val indexed = original.copyOf()
        sample.delays.forEach { indexed[it] = 10; indexed[it + 1] = 0 }
        assertArrayEquals(indexed, GifSourceMetadata.indexedStream(sample.bytes.inputStream()).use { it.readBytes() })
        assertArrayEquals(indexed, GifSourceMetadata.indexedStream(sample.bytes.inputStream()).use(::bytewise))
        assertArrayEquals(original, sample.bytes)
    }

    private fun reject(sample: Fixture, label: String) {
        val original = sample.bytes.copyOf()
        for (mode in 0..2) {
            val failure = runCatching {
                when (mode) {
                    0 -> GifSourceMetadata.read(sample.bytes.inputStream(), URI)
                    1 -> GifSourceMetadata.indexedStream(sample.bytes.inputStream()).use { it.readBytes() }
                    else -> GifSourceMetadata.indexedStream(sample.bytes.inputStream()).use(::bytewise)
                }
            }.exceptionOrNull()
            assertTrue(label + ", mode " + mode, failure is IllegalArgumentException)
            assertEquals("A GIF frame has invalid compressed image data.", failure?.message)
            assertArrayEquals(original, sample.bytes)
        }
    }

    private fun bytewise(input: InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        while (true) {
            val byte = input.read()
            if (byte < 0) return output.toByteArray()
            output.write(byte)
        }
    }

    private fun fullTableCodes(): List<Pair<Int, Int>> {
        val codes = mutableListOf(4 to 3)
        // This independently specified literal ordinal schedule does not simulate a decoder.
        for (ordinal in 1..4091) codes += ((ordinal - 1) % 2) to literalWidth(ordinal)
        return codes + listOf(4095 to 12, 0 to 12, 5 to 12)
    }

    private fun literalWidth(ordinal: Int): Int = when {
        ordinal < 4 -> 3
        ordinal < 12 -> 4
        ordinal < 28 -> 5
        ordinal < 60 -> 6
        ordinal < 124 -> 7
        ordinal < 252 -> 8
        ordinal < 508 -> 9
        ordinal < 1020 -> 10
        ordinal < 2044 -> 11
        else -> 12
    }

    private fun pack(codes: List<Pair<Int, Int>>): ByteArray {
        val output = ByteArrayOutputStream()
        var pending = 0; var bits = 0
        for ((value, width) in codes) {
            require(width in 3..12 && value in 0 until (1 shl width))
            pending = pending or (value shl bits)
            bits += width
            while (bits >= 8) {
                output.write(pending and 255); pending = pending ushr 8; bits -= 8
            }
        }
        if (bits > 0) output.write(pending and 255)
        return output.toByteArray()
    }

    private fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private companion object { const val URI = "content://fixture/lzw-corpus" }
}
