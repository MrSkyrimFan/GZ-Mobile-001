package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DngSensorTilesTest {
    @Test fun tiledAndStrippedSensorsProduceTheSameActiveSamplesAndCalibratedRows() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val tiled = fixture(order)
            val stripped = fixture(order, tiled = false)
            val actual = DngSensor.decode(tiled.bytes)
            val expected = DngSensor.decode(stripped.bytes)
            assertEquals(DngSensor.ActiveArea(1, 1, 20, 18), actual.metadata.activeArea)
            assertTrue(tiled.sampleOffsets.zipWithNext().all { (a, b) -> a > b })
            for (y in 0 until actual.height) {
                val sourceRow = FloatArray(actual.width * 3)
                val tileRow = FloatArray(actual.width * 3)
                expected.writeCameraRgbRow(y, sourceRow)
                actual.writeCameraRgbRow(y, tileRow)
                assertArrayEquals(sourceRow, tileRow, 0f)
                for (x in 0 until actual.width) assertEquals(raw(x + 1, y + 1), actual.rawSample(x, y))
            }
            val fromTiles = RegularDngSource.open(tiled.bytes.inputStream())
            val fromStrips = RegularDngSource.open(stripped.bytes.inputStream())
            assertEquals(tiled.bytes.size.toLong(), fromTiles.identity.byteLength)
            assertTrue(fromTiles.identity.sha256 != fromStrips.identity.sha256)
            val tiledPng = ByteArrayOutputStream()
            val strippedPng = ByteArrayOutputStream()
            fromTiles.writePng(tiledPng, 0f)
            fromStrips.writePng(strippedPng, 0f)
            assertArrayEquals(strippedPng.toByteArray(), tiledPng.toByteArray())
        }
    }

    @Test fun eachLosslessTileHasItsOwnPaddedSampleViewAndCanReshapeItsJpegFrame() {
        for (components in listOf(1, 2)) {
            val input = fixture(ByteOrder.LITTLE_ENDIAN, compressed = true, jpegComponents = components)
            val actual = DngSensor.decode(input.bytes)
            for (y in 0 until actual.height) for (x in 0 until actual.width) {
                assertEquals("($x, $y)", raw(x + 1, y + 1), actual.rawSample(x, y))
            }
            val decoded = RegularDngSource.open(input.bytes.inputStream())
            assertEquals(17, decoded.identity.width)
            assertEquals(19, decoded.identity.height)
        }
    }

    @Test fun incompleteMixedOverlappingAndUnpaddedLayoutsFailBeforeReturningPixels() {
        val input = fixture(ByteOrder.LITTLE_ENDIAN)
        val bad = listOf(
            fixture(ByteOrder.LITTLE_ENDIAN, extraStripTag = true).bytes,
            input.edit { putShort(input.entry.getValue(322) + 8, 15) },
            input.edit { putInt(input.entry.getValue(325) + 4, 3) },
            input.edit { putInt(input.data.getValue(324) + 4, input.sampleOffsets[0]) },
            input.edit { putInt(input.data.getValue(324) + 4, input.data.getValue(324)) },
            input.edit { putInt(input.data.getValue(325) + 4, 18) },
            input.bytes.copyOf(input.bytes.size - 1)
        )
        bad.forEach { bytes -> assertThrows(DngSensor.Malformed::class.java) { DngSensor.decode(bytes) } }
        val compressed = fixture(ByteOrder.BIG_ENDIAN, compressed = true)
        val shortJpeg = compressed.edit { putInt(compressed.data.getValue(325), 24) }
        assertThrows(DngSensor.Malformed::class.java) { DngSensor.decode(shortJpeg) }
    }

    @Test fun oversizedPaddingIsRejectedBeforeAllocatingAnIndexOrDecodingTiles() {
        val input = fixture(ByteOrder.BIG_ENDIAN)
        val oversized = input.edit {
            putShort(input.entry.getValue(256) + 8, 1_400)
            putShort(input.entry.getValue(257) + 8, 1_400)
            putShort(input.entry.getValue(322) + 8, 1_024)
            putInt(input.entry.getValue(323) + 8, 1_024)
        }
        assertThrows(DngSensor.Unsupported::class.java) { DngSensor.decode(oversized) }
    }

    private data class Wire(
        val bytes: ByteArray, val order: ByteOrder, val sampleOffsets: List<Int>,
        val entry: Map<Int, Int>, val data: Map<Int, Int>
    ) {
        fun edit(block: ByteBuffer.() -> Unit): ByteArray = bytes.copyOf().also {
            ByteBuffer.wrap(it).order(order).block()
        }
    }

    private data class Field(val tag: Int, val type: Int, val count: Int, val bytes: ByteArray)

    private fun fixture(
        order: ByteOrder,
        tiled: Boolean = true,
        compressed: Boolean = false,
        extraStripTag: Boolean = false,
        jpegComponents: Int = 1
    ): Wire {
        fun values(tag: Int, type: Int, vararg elements: Int): Field {
            val size = if (type == 3) 2 else 4
            val buffer = ByteBuffer.allocate(elements.size * size).order(order)
            elements.forEach { if (type == 3) buffer.putShort(it.toShort()) else buffer.putInt(it) }
            val count = if (type == 5 || type == 10) elements.size / 2 else elements.size
            return Field(tag, type, count, buffer.array())
        }
        fun shorts(tag: Int, vararg elements: Int) = values(tag, 3, *elements)
        val blocks = if (tiled) {
            List(4) { tile -> IntArray(256) { i -> raw((tile % 2) * 16 + i % 16, (tile / 2) * 16 + i / 16) } }
        } else {
            listOf(IntArray(19 * 21) { raw(it % 19, it / 19) })
        }
        val encoded = blocks.map { samples ->
            if (compressed) losslessJpeg(samples, jpegComponents)
            else ByteBuffer.allocate(samples.size * 2).order(order).apply {
                samples.forEach { putShort(it.toShort()) }
            }.array()
        }
        val offsetTag = if (tiled) 324 else 273
        val countTag = if (tiled) 325 else 279
        val model = "Tile fixture\u0000".toByteArray(Charsets.US_ASCII)
        val fields = (listOf(
            shorts(256, 19), shorts(257, 21), shorts(258, 16),
            shorts(259, if (compressed) 7 else 1), shorts(262, 32_803), shorts(274, 1),
            shorts(33_421, 2, 2), Field(33_422, 1, 4, byteArrayOf(0, 1, 1, 2)),
            Field(50_706, 1, 4, byteArrayOf(1, 7, 1, 0)), Field(50_708, 2, model.size, model),
            values(50_721, 10, 1, 1, 0, 1, 0, 1, 0, 1, 1, 1, 0, 1, 0, 1, 0, 1, 1, 1),
            values(50_728, 5, 1, 1, 1, 1, 1, 1), shorts(50_778, 21),
            values(50_829, 4, 1, 1, 20, 18),
            values(offsetTag, 4, *IntArray(encoded.size)),
            values(countTag, 4, *encoded.map { it.size }.toIntArray())
        ) + if (tiled) listOfNotNull(shorts(322, 16), values(323, 4, 16), shorts(278, 21).takeIf { extraStripTag })
            else listOf(shorts(278, 21))).sortedBy { it.tag }

        val out = ByteBuffer.allocate(8_192).order(order)
        val little = order == ByteOrder.LITTLE_ENDIAN
        out.putShort(if (little) 0x4949 else 0x4d4d).putShort(42).putInt(8)
        out.putShort(fields.size.toShort())
        var end = 8 + 2 + fields.size * 12 + 4
        fun append(bytes: ByteArray): Int {
            if (end % 2 != 0) end++
            val start = end
            out.position(start)
            out.put(bytes)
            end += bytes.size
            return start
        }
        val entries = mutableMapOf<Int, Int>()
        val data = mutableMapOf<Int, Int>()
        fields.forEachIndexed { i, field ->
            val base = 10 + i * 12
            entries[field.tag] = base
            out.position(base)
            out.putShort(field.tag.toShort()).putShort(field.type.toShort()).putInt(field.count)
            data[field.tag] = if (field.bytes.size <= 4) {
                out.put(field.bytes)
                base + 8
            } else {
                append(field.bytes).also { out.putInt(base + 8, it) }
            }
        }
        val offsets = IntArray(encoded.size)
        for (i in encoded.indices.reversed()) offsets[i] = append(encoded[i])
        offsets.forEachIndexed { i, offset -> out.putInt(data.getValue(offsetTag) + 4 * i, offset) }
        return Wire(out.array().copyOf(end), order, offsets.toList(), entries, data)
    }

    // Predictor 1 with five-bit category codes. The stored frame dimensions
    // differ from the TIFF tile while the total sample count stays exact.
    private fun losslessJpeg(samples: IntArray, components: Int): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        out.writeShort(0xffd8)
        out.writeShort(0xffc4)
        out.writeShort(2 + 1 + 16 + 17)
        out.writeByte(0)
        repeat(16) { out.writeByte(if (it == 4) 17 else 0) }
        repeat(17) { out.writeByte(it) }
        out.writeShort(0xffc3)
        out.writeShort(8 + 3 * components)
        out.writeByte(16)
        out.writeShort(32 / components)
        out.writeShort(8)
        out.writeByte(components)
        repeat(components) {
            out.writeByte(it + 1)
            out.writeByte(0x11)
            out.writeByte(0)
        }
        out.writeShort(0xffda)
        out.writeShort(6 + 2 * components)
        out.writeByte(components)
        repeat(components) {
            out.writeByte(it + 1)
            out.writeByte(0)
        }
        out.write(byteArrayOf(1, 0, 0))

        var queued = 0
        var bitCount = 0
        fun bits(value: Int, count: Int) {
            for (position in count - 1 downTo 0) {
                queued = (queued shl 1) or ((value ushr position) and 1)
                if (++bitCount == 8) {
                    out.writeByte(queued)
                    if (queued == 255) out.writeByte(0)
                    bitCount = 0
                    queued = 0
                }
            }
        }
        val scanStride = 8 * components
        samples.forEachIndexed { i, sample ->
            val previous = when {
                i < components -> 32_768
                i % scanStride < components -> samples[i - scanStride]
                else -> samples[i - components]
            }
            val delta = sample - previous
            val category = Int.SIZE_BITS - Integer.numberOfLeadingZeros(kotlin.math.abs(delta))
            bits(category, 5)
            bits(if (delta >= 0) delta else delta + (1 shl category) - 1, category)
        }
        if (bitCount != 0) {
            val padding = 8 - bitCount
            bits((1 shl padding) - 1, padding)
        }
        out.writeShort(0xffd9)
        return bytes.toByteArray()
    }

    private fun raw(x: Int, y: Int): Int = if (x < 19 && y < 21) 800 + y * 39 + x * 11 else 19_000
}
