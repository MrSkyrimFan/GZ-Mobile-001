package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class PrecisionTiff16Test {
    @Test fun srgbWritesExactAdjacentSixteenBitValuesAndEmbedsTheWholeProfile() {
        val profile = srgb()
        assertEquals("b77f2f6ceeb42687909c56194c90920e2815f208dcd7844abc24e49ff23aafe2", sha256(profile))
        val output = RecordingStream()
        val source = floatArrayOf(.2140482068f, .2140623331f, .2140764445f, -.5f, .5f, 2f)
        val info = PrecisionTiff16.writeLinearRgb(2, 1, output, PrecisionTiff16.ColorSpace.SRGB, profile) { y, row ->
            assertEquals(0, y)
            source.copyInto(row)
        }
        val bytes = output.toByteArray()
        assertEquals(PrecisionTiff16.Info(2, 1, false, PrecisionTiff16.ColorSpace.SRGB, 1, bytes.size.toLong()), info)
        val tiff = ClassicTiff(bytes)
        tiff.assertCommon(2, 1, channels = 3)
        assertFalse(tiff.has(338))
        assertArrayEquals(intArrayOf(12), tiff.unsigned(279))
        assertEquals(1, tiff.unsigned(278).single())
        assertArrayEquals(profile, tiff.profile())
        assertArrayEquals(intArrayOf(32_768, 32_769, 32_770, 0, 48_192, 65_535), tiff.samples())
        assertFalse(output.closed)
        assertFalse(output.flushed)
        assertEquals(2, output.blocks.size)
    }

    @Test fun displayP3UsesTheSameSdrTransferAndUnassociatedAlpha() {
        val profile = displayP3()
        assertEquals("ebba758d60a180ffd6cf6f62ecb29aa6f002c5cde0816c4ebbab570b3857bdee", sha256(profile))
        val originalProfile = profile.copyOf()
        val out = RecordingStream()
        var cancellations = 0
        val space = PrecisionTiff16.ColorSpace.DISPLAY_P3
        val info = PrecisionTiff16.writeLinearRgb(3, 1, out, space, profile,
            hasAlpha = true, exposureEv = 1f, cancelCheck = {
                if (++cancellations == 2) profile.fill(0)
            }) { _, row ->
            floatArrayOf(
                .2140482068f, .2140623331f, .2140764445f, 0f,
                -.2f, .0001f, .9f, 32_769f / 65_535f,
                0f, 1f, .125f, 1f / 65_535f
            ).copyInto(row)
        }
        assertEquals(space, info.colorSpace)
        assertTrue(info.hasAlpha)
        val tiff = ClassicTiff(out.toByteArray())
        tiff.assertCommon(3, 1, channels = 4)
        assertEquals(2, tiff.unsigned(338).single())
        assertArrayEquals(originalProfile, tiff.profile())
        assertArrayEquals(
            intArrayOf(44_947, 44_948, 44_950, 0, 0, 169, 65_535, 32_769, 0, 65_535, 35_199, 1),
            tiff.samples()
        )
    }

    @Test fun multipleStripsUseExactContiguousOffsetsAndAShortLastStrip() {
        val width = 1400
        val height = 17
        val out = RecordingStream()
        val profile = srgb()
        val info = PrecisionTiff16.writeLinearRgb(width, height, out, PrecisionTiff16.ColorSpace.SRGB, profile,
            exposureEv = -1f) { y, row ->
            for (x in 0 until width) {
                row[x * 3] = if (y % 2 == 0) .5f else 2f
                row[x * 3 + 1] = if (x == width - 1) .0002f else -1f
                row[x * 3 + 2] = 0f
            }
        }
        val bytes = out.toByteArray()
        assertEquals(bytes.size.toLong(), info.byteCount)
        assertEquals(3, info.stripCount)
        assertEquals(18, out.blocks.size)
        assertTrue(out.blocks.drop(1).all { it == 8_400 })
        val tiff = ClassicTiff(bytes)
        tiff.assertCommon(width, height, channels = 3)
        assertEquals(7, tiff.unsigned(278).single())
        val offsets = tiff.unsigned(273)
        val counts = tiff.unsigned(279)
        assertArrayEquals(intArrayOf(58_800, 58_800, 25_200), counts)
        assertEquals(tiff.profileEnd, offsets[0])
        assertArrayEquals(intArrayOf(offsets[0], offsets[0] + counts[0], offsets[0] + counts[0] + counts[1]), offsets)
        assertEquals(bytes.size, offsets.last() + counts.last())
        val samples = tiff.samples()
        for (y in 0 until height) {
            val first = y * width * 3
            val last = first + (width - 1) * 3
            val red = if (y % 2 == 0) 35_199 else 65_535
            assertArrayEquals(intArrayOf(red, 0, 0), samples.copyOfRange(first, first + 3))
            assertArrayEquals(intArrayOf(red, 85, 0), samples.copyOfRange(last, last + 3))
        }
    }

    @Test fun invalidProfileDeclarationsFailBeforeAnyDestinationOrRowChanges() {
        val rgb = srgb()
        val p3 = displayP3()
        val cases = listOf(
            rgb.copyOf(131),
            ByteArray(PrecisionTiff16.MAX_PROFILE_BYTES + 1),
            rgb.edited { putInt(0, rgb.size + 4) },
            rgb.edited { putInt(8, 0x02100000) },
            rgb.edited { putInt(12, 0x73636e72) }, // scnr
            rgb.edited { putInt(16, 0x434d594b) }, // CMYK
            rgb.edited { putInt(20, 0x4c616220) }, // Lab
            rgb.edited { putShort(26, 13) },
            rgb.edited { putInt(36, 0) },
            rgb.edited { putInt(44, 0) },
            rgb.edited { putInt(64, 4) },
            rgb.edited { putInt(68, 0) },
            rgb.edited { put(102, 1) },
            rgb.edited { putInt(128, 9) },
            rgb.edited { putInt(132, 0x41324230) }, // A2B0 override.
            rgb.edited { putInt(136, -1) },
            rgb.edited { putInt(140, Int.MAX_VALUE) },
            rgb.edited { putInt(196, 444) }, // Red colorant falsely relabeled as green.
            rgb.edited { putInt(412, 0) },
            rgb.edited { putInt(516, 0x00023333) }, // A materially different transfer.
            rgb.edited { putInt(276, Int.MAX_VALUE) }, // 'desc' string offset out of bounds.
            p3.edited { put(84, (get(84).toInt() xor 1).toByte()) }
        )
        val target = RecordingStream().apply { write(17) }
        var rows = 0
        for ((index, broken) in cases.withIndex()) {
            val declared = if (index == cases.lastIndex) PrecisionTiff16.ColorSpace.DISPLAY_P3
                else PrecisionTiff16.ColorSpace.SRGB
            assertThrows("Broken ICC " + index, IllegalArgumentException::class.java) {
                PrecisionTiff16.writeLinearRgb(1, 1, target, declared, broken) { _, _ -> rows++ }
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            PrecisionTiff16.writeLinearRgb(1, 1, target, PrecisionTiff16.ColorSpace.SRGB, p3) { _, _ -> rows++ }
        }
        assertThrows(IllegalArgumentException::class.java) {
            PrecisionTiff16.writeLinearRgb(1, 1, target, PrecisionTiff16.ColorSpace.DISPLAY_P3, rgb) { _, _ -> rows++ }
        }
        assertArrayEquals(byteArrayOf(17), target.toByteArray())
        assertEquals(0, rows)
        assertFalse(target.closed)
    }

    @Test fun cancellationOrIncompleteRowsCannotWritePartiallyEncodedSamples() {
        val profile = srgb()
        val space = PrecisionTiff16.ColorSpace.SRGB
        val cancelled = CancellationException("Superseded TIFF output")
        val unopened = RecordingStream().apply { write(83) }
        assertSame(cancelled, assertThrows(CancellationException::class.java) {
            PrecisionTiff16.writeLinearRgb(1, 1, unopened, space, profile, cancelCheck = { throw cancelled }) {
                _, _ -> error("Unexpected row")
            }
        })
        for ((width, height) in listOf(0 to 1, 1 to 0, PrecisionTiff16.MAX_EDGE + 1 to 1, 1 to Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) {
                PrecisionTiff16.writeLinearRgb(width, height, unopened, space, profile) { _, _ -> error("Unexpected row") }
            }
        }
        for (exposure in listOf(Float.NaN, Float.POSITIVE_INFINITY, 2.01f)) {
            assertThrows(IllegalArgumentException::class.java) {
                PrecisionTiff16.writeLinearRgb(1, 1, unopened, space, profile, exposureEv = exposure) {
                    _, _ -> error("Unexpected row")
                }
            }
        }
        assertArrayEquals(byteArrayOf(83), unopened.toByteArray())
        assertTrue(unopened.blocks.isEmpty())

        val pending = RecordingStream()
        var inSecondRow = false
        assertSame(cancelled, assertThrows(CancellationException::class.java) {
            PrecisionTiff16.writeLinearRgb(2, 3, pending, space, profile,
                cancelCheck = { if (inSecondRow) throw cancelled }) { index, row ->
                row.fill(.5f)
                inSecondRow = index == 1
            }
        })
        assertEquals(listOf(pending.size() - 12, 12), pending.blocks)
        assertFalse(pending.closed)

        for (alpha in listOf(Float.NaN, Float.POSITIVE_INFINITY, -0.1f, 1.1f)) {
            val partial = RecordingStream()
            assertThrows(IllegalArgumentException::class.java) {
                PrecisionTiff16.writeLinearRgb(1, 1, partial, space, profile, hasAlpha = true) { _, row ->
                    row.fill(.5f)
                    row[3] = alpha
                }
            }
            assertEquals(listOf(partial.size()), partial.blocks)
        }
        val incomplete = RecordingStream()
        assertThrows(IllegalArgumentException::class.java) {
            PrecisionTiff16.writeLinearRgb(1, 1, incomplete, space, profile) { _, row -> row[0] = .5f }
        }
        assertEquals(listOf(incomplete.size()), incomplete.blocks)
    }

    private class ClassicTiff(private val bytes: ByteArray) {
        private val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        private data class Field(val type: Int, val count: Int, val data: Int)
        private val tags: Map<Int, Field>

        init {
            assertEquals(0x49, input.get().toInt())
            assertEquals(0x49, input.get().toInt())
            assertEquals(42, input.short.toInt())
            val directory = input.int
            assertEquals(8, directory)
            input.position(directory)
            val fieldCount = input.short.toInt()
            var before = 0
            tags = buildMap {
                repeat(fieldCount) {
                    val tag = input.short.toInt() and 65_535
                    assertTrue(tag > before)
                    before = tag
                    val type = input.short.toInt()
                    val count = input.int
                    val inline = input.position()
                    val offset = input.int
                    val size = count * when (type) {
                        3 -> 2
                        4 -> 4
                        5 -> 8
                        7 -> 1
                        else -> error("Unknown TIFF field type")
                    }
                    val data = if (size <= 4) inline else offset
                    assertTrue((data and 1) == 0)
                    assertTrue(data in 0..bytes.size - size)
                    put(tag, Field(type, count, data))
                }
            }
            assertEquals(0, input.int)
        }

        fun has(tag: Int): Boolean = tag in tags

        fun unsigned(tag: Int): IntArray {
            val field = tags.getValue(tag)
            return when (field.type) {
                3 -> IntArray(field.count) { word(field.data + 2 * it) }
                4 -> IntArray(field.count) { input.getInt(field.data + 4 * it) }
                else -> error("Unexpected TIFF integer type")
            }
        }

        val profileEnd: Int
            get() = tags.getValue(34_675).let { it.data + it.count }

        fun profile(): ByteArray {
            val field = tags.getValue(34_675)
            assertEquals(7, field.type)
            return bytes.copyOfRange(field.data, field.data + field.count)
        }

        fun samples(): IntArray {
            val lengths = unsigned(279)
            val offsets = unsigned(273)
            val samples = IntArray(lengths.sum() / 2)
            var out = 0
            for (index in offsets.indices) {
                for (offset in offsets[index] until offsets[index] + lengths[index] step 2) {
                    samples[out++] = word(offset)
                }
            }
            assertEquals(samples.size, out)
            return samples
        }

        fun assertCommon(width: Int, height: Int, channels: Int) {
            assertEquals(width, unsigned(256).single())
            assertEquals(height, unsigned(257).single())
            assertArrayEquals(IntArray(channels) { 16 }, unsigned(258))
            assertEquals(1, unsigned(259).single())
            assertEquals(2, unsigned(262).single())
            assertEquals(1, unsigned(274).single())
            assertEquals(channels, unsigned(277).single())
            for (tag in listOf(282, 283)) {
                val field = tags.getValue(tag)
                assertEquals(5, field.type)
                assertEquals(1, input.getInt(field.data))
                assertEquals(1, input.getInt(field.data + 4))
            }
            assertEquals(1, unsigned(284).single())
            assertEquals(1, unsigned(296).single())
            assertArrayEquals(IntArray(channels) { 1 }, unsigned(339))
            assertEquals(profileEnd, unsigned(273).first())
        }

        private fun word(offset: Int): Int = input.getShort(offset).toInt() and 65_535
    }

    private class RecordingStream : ByteArrayOutputStream() {
        val blocks = mutableListOf<Int>()
        var closed = false
        var flushed = false
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            blocks += length
            super.write(bytes, offset, length)
        }

        override fun close() { closed = true }
        override fun flush() { flushed = true }
    }

    private fun ByteArray.edited(change: ByteBuffer.() -> Unit): ByteArray =
        copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.BIG_ENDIAN).apply(change) }

    private fun srgb(): ByteArray = Base64.getDecoder().decode(SRGB_PROFILE)

    private fun displayP3(): ByteArray = Base64.getDecoder().decode(P3_PROFILE)

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private companion object {
        // Independent v4 matrix/TRC fixtures with XYZ triples derived from W3C CSS Color 4 primaries.
        const val SRGB_PROFILE =
            "AAACGAAAAAAEMAAAbW50clJHQiBYWVogB+oACwAcAAAAAAAAYWNzcAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAAAAAAEAAPbW" +
            "AAEAAAAA0y0AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAKZGVzYwAAAPwAAAA0" +
            "Y3BydAAAATAAAABMd3RwdAAAAXwAAAAUY2hhZAAAAZAAAAAsclhZWgAAAbwAAAAUZ1hZWgAAAdAAAAAUYlhZWgAAAeQAAAAU" +
            "clRSQwAAAfgAAAAgZ1RSQwAAAfgAAAAgYlRSQwAAAfgAAAAgbWx1YwAAAAAAAAABAAAADGVuVVMAAAAYAAAAHABzAFIARwBC" +
            "ACAARgBpAHgAdAB1AHIAZW1sdWMAAAAAAAAAAQAAAAxlblVTAAAAMAAAABwASQBuAGQAZQBwAGUAbgBkAGUAbgB0ACAAdABl" +
            "AHMAdAAgAGYAaQB4AHQAdQByAGVYWVogAAAAAAAA9tYAAQAAAADTLXNmMzIAAAAAAAEMRQAABeD///MnAAAHlgAA/Y3///uh" +
            "///9ogAAA9sAAMB7WFlaIAAAAAAAAG+iAAA49QAAA5FYWVogAAAAAAAAYpkAALeGAAAY2lhZWiAAAAAAAAAkoQAAD4UAALbP" +
            "cGFyYQAAAAAAAwAAAAJmZgAA8qcAAA1ZAAAT0AAACls="
        const val P3_PROFILE =
            "AAACLAAAAAAEMAAAbW50clJHQiBYWVogB+oACwAcAAAAAAAAYWNzcAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAAAAAAEAAPbW" +
            "AAEAAAAA0y0AAAAA7ERY42ufJKq0LrAU6Cjs6wAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAKZGVzYwAAAPwAAABA" +
            "Y3BydAAAATwAAABMd3RwdAAAAYgAAAAUY2hhZAAAAZwAAAAsclhZWgAAAcgAAAAUZ1hZWgAAAdwAAAAUYlhZWgAAAfAAAAAU" +
            "clRSQwAAAgQAAAAoZ1RSQwAAAgQAAAAoYlRSQwAAAgQAAAAobWx1YwAAAAAAAAABAAAADGVuVVMAAAAkAAAAHABEAGkAcwBw" +
            "AGwAYQB5ACAAUAAzACAARgBpAHgAdAB1AHIAZW1sdWMAAAAAAAAAAQAAAAxlblVTAAAAMAAAABwASQBuAGQAZQBwAGUAbgBk" +
            "AGUAbgB0ACAAdABlAHMAdAAgAGYAaQB4AHQAdQByAGVYWVogAAAAAAAA9tYAAQAAAADTLXNmMzIAAAAAAAEMRQAABeD///Mn" +
            "AAAHlgAA/Y3///uh///9ogAAA9sAAMB7WFlaIAAAAAAAAIPhAAA9v////7tYWVogAAAAAAAASsEAALE1AAAKuVhZWiAAAAAA" +
            "AAAoOgAAEQsAAMjGcGFyYQAAAAAABAAAAAJmZgAA8qcAAA1ZAAAT0AAAClsAAAAAAAAAAA=="
    }
}
