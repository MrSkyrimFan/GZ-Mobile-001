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

    @Test fun packedStripsAndFullEdgeTilesPreserveEveryActiveSampleInBothByteOrders() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            for (depth in listOf(12, 14)) {
                val tiles = fixture(order, packedDepth = depth)
                val strips = fixture(order, tiled = false, packedDepth = depth)
                assertEquals(listOf(32 * depth, 32 * depth, 32 * depth, 32 * depth), byteCounts(tiles, 325, 4))
                val expectedStripRow = if (depth == 12) 29 else 34
                assertEquals(listOf(8 * expectedStripRow, 8 * expectedStripRow, 5 * expectedStripRow),
                    byteCounts(strips, 279, 3))
                val tiled = DngSensor.decode(tiles.bytes)
                val stripped = DngSensor.decode(strips.bytes)
                val white = (1 shl depth) - 1
                assertEquals(white, tiled.metadata.whiteLevel)
                assertEquals(white, stripped.metadata.whiteLevel)
                assertEquals(DngSensor.ActiveArea(1, 1, 20, 18), tiled.metadata.activeArea)
                assertEquals(tiled.metadata.activeArea, stripped.metadata.activeArea)
                for (y in 0 until tiled.height) for (x in 0 until tiled.width) {
                    val native = raw(x + 1, y + 1)
                    assertEquals(native, tiled.rawSample(x, y))
                    assertEquals(native, stripped.rawSample(x, y))
                    assertEquals(native.toFloat() / white, tiled.linearSample(x, y), 0.0000001f)
                }
            }
        }
    }

    @Test fun sixteenBitSubTileBlocksRestoreTheLogicalMosaicAndNativeCrop() {
        val layouts = listOf(
            Triple(ByteOrder.LITTLE_ENDIAN, 2 to 4, 3),
            Triple(ByteOrder.BIG_ENDIAN, 4 to 8, 4)
        )
        for ((order, blocks, tagType) in layouts) {
            val tiled = fixture(order, subTileBlocks = blocks, subTileTagType = tagType, innerCrop = true)
            val rowMajor = fixture(order, tiled = false, innerCrop = true)
            assertTrue(tiled.sampleOffsets.zipWithNext().all { (a, b) -> a > b })
            val frame = DngSensor.decode(tiled.bytes)
            assertEquals(DngSensor.ActiveArea(1, 1, 20, 18), frame.metadata.activeArea)
            assertEquals(DngSensor.DefaultCrop(2, 3, 15, 14), frame.metadata.defaultCrop)
            // This independently defined lattice crosses both block and 16px tile edges.
            // The padded right and bottom samples must not enter ActiveArea.
            for (y in 0 until frame.height) for (x in 0 until frame.width) {
                assertEquals("$blocks sample ($x, $y)", raw(x + 1, y + 1), frame.rawSample(x, y))
            }
            val native = RegularDngSource.open(tiled.bytes.inputStream())
            val reference = RegularDngSource.open(rowMajor.bytes.inputStream())
            assertEquals(15, native.identity.width)
            assertEquals(14, native.identity.height)
            val cropped = ByteArrayOutputStream()
            val expected = ByteArrayOutputStream()
            native.writePng(cropped, 0f)
            reference.writePng(expected, 0f)
            assertArrayEquals(expected.toByteArray(), cropped.toByteArray())
        }

        val order = ByteOrder.LITTLE_ENDIAN
        val blocks = 2 to 4
        val input = fixture(order, subTileBlocks = blocks)
        val tag = input.data.getValue(50_974)
        listOf(
            input.edit { putShort(tag, 0) },
            input.edit { putShort(tag, 1) },
            input.edit { putShort(tag, 3) },
            input.edit { putInt(input.entry.getValue(50_974) + 4, 1) }
        ).forEach { bytes ->
            assertThrows(DngSensor.Malformed::class.java) { DngSensor.decode(bytes) }
        }
        listOf(
            fixture(order, subTileBlocks = blocks, backward = byteArrayOf(1, 1, 0, 0)),
            fixture(order, subTileBlocks = blocks, tiled = false),
            fixture(order, subTileBlocks = blocks, packedDepth = 12),
            fixture(order, subTileBlocks = blocks, compressed = true),
            fixture(order, subTileBlocks = blocks, rowFields = 3),
            fixture(order, subTileBlocks = blocks, columnFields = 3)
        ).forEach { unsupported ->
            assertThrows(DngSensor.Unsupported::class.java) { DngSensor.decode(unsupported.bytes) }
        }
        val defaultBlocks = fixture(order, tiled = false, subTileBlocks = 1 to 1,
            backward = byteArrayOf(1, 1, 0, 0))
        val defaultFrame = DngSensor.decode(defaultBlocks.bytes)
        for (y in 0 until defaultFrame.height) for (x in 0 until defaultFrame.width) {
            assertEquals(raw(x + 1, y + 1), defaultFrame.rawSample(x, y))
        }
    }

    @Test fun packedBlocksRejectWrongLengthsOverlapsAndFillOrder() {
        val tiles = fixture(ByteOrder.BIG_ENDIAN, packedDepth = 14)
        val strips = fixture(ByteOrder.LITTLE_ENDIAN, tiled = false, packedDepth = 12)
        val sixteen = fixture(ByteOrder.LITTLE_ENDIAN)
        val malformed = listOf(
            tiles.edit { putInt(tiles.data.getValue(325), 447) },
            tiles.edit { putInt(tiles.data.getValue(325), 449) },
            tiles.edit { putInt(tiles.data.getValue(324) + 4, tiles.sampleOffsets[0]) },
            strips.edit { putInt(strips.data.getValue(279) + 8, 144) },
            strips.bytes.copyOf(strips.bytes.size - 1),
            sixteen.edit { putShort(sixteen.data.getValue(258), 12) }
        )
        malformed.forEach { bytes ->
            assertThrows(DngSensor.Malformed::class.java) { DngSensor.decode(bytes) }
        }
        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(tiles.edit { putShort(tiles.data.getValue(266), 2) })
        }
    }

    private fun byteCounts(wire: Wire, tag: Int, count: Int): List<Int> {
        val data = ByteBuffer.wrap(wire.bytes).order(wire.order)
        return List(count) { data.getInt(wire.data.getValue(tag) + it * 4) }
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

    @Test fun rowAndColumnFieldsShareTheLogicalLatticeAcrossPackedAndLosslessTiles() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val ordinary = DngSensor.decode(fixture(order).bytes)
            val packed = fixture(order, packedDepth = 14, rowFields = 4, columnFields = 3)
            val jpeg = fixture(order, compressed = true, rowFields = 4, columnFields = 3)
            val frames = listOf(packed, jpeg).map { DngSensor.decode(it.bytes) }
            for ((index, frame) in frames.withIndex()) {
                assertEquals(DngSensor.ActiveArea(1, 1, 20, 18), frame.metadata.activeArea)
                assertEquals(17, frame.width)
                assertEquals(19, frame.height)
                assertEquals(if (index == 0) 16_383 else 65_535, frame.metadata.whiteLevel)
                // Every raw sample is checked against the logical lattice rather than the other decoder.
                // Logical (0,0) maps to stored (7,6); logical (10,2) crosses both 16px tile edges.
                assertEquals(raw(1, 1), frame.rawSample(0, 0))
                assertEquals(raw(11, 3), frame.rawSample(10, 2))
                for (y in 0 until frame.height) for (x in 0 until frame.width) {
                    assertEquals("format $index sample ($x, $y)", raw(x + 1, y + 1), frame.rawSample(x, y))
                }
            }
            for (y in 0 until ordinary.height) {
                val scanline = FloatArray(ordinary.width * 3)
                val rendered = FloatArray(ordinary.width * 3)
                ordinary.writeCameraRgbRow(y, scanline)
                frames.last().writeCameraRgbRow(y, rendered)
                assertArrayEquals(scanline, rendered, 0f)
            }
        }
    }

    @Test fun rowOnlyFieldsAcceptedAtVersionTwelveAndMalformedDemandsCannotReturnPixels() {
        val rowOnly = fixture(ByteOrder.LITTLE_ENDIAN, tiled = false, packedDepth = 12, rowFields = 4,
            backward = byteArrayOf(1, 2, 0, 0))
        val frame = DngSensor.decode(rowOnly.bytes)
        assertEquals("1.2.0.0", frame.metadata.backwardVersion)
        assertEquals(raw(1, 1), frame.rawSample(0, 0))
        assertEquals(raw(17, 19), frame.rawSample(16, 18))
        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(rowOnly.edit { position(rowOnly.data.getValue(50_707)); put(byteArrayOf(1, 1, 0, 0)) })
        }
        assertThrows(DngSensor.Malformed::class.java) {
            DngSensor.decode(rowOnly.edit { putShort(rowOnly.data.getValue(50_975), 0) })
        }
        assertThrows(DngSensor.Malformed::class.java) {
            DngSensor.decode(rowOnly.edit { putShort(rowOnly.data.getValue(50_975), 22) })
        }

        val both = fixture(ByteOrder.BIG_ENDIAN, rowFields = 4, columnFields = 3)
        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(both.edit { position(both.data.getValue(50_707)); put(byteArrayOf(1, 7, 0, 0)) })
        }
        assertThrows(DngSensor.Malformed::class.java) {
            DngSensor.decode(both.edit { putInt(both.data.getValue(52_547), 20) })
        }
        assertThrows(DngSensor.Malformed::class.java) {
            DngSensor.decode(both.edit { putShort(both.entry.getValue(52_547) + 2, 1) })
        }
        assertThrows(DngSensor.Malformed::class.java) {
            DngSensor.decode(both.edit { putShort(both.entry.getValue(52_547), 50_975.toShort()) })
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
        jpegComponents: Int = 1,
        packedDepth: Int? = null,
        rowFields: Int = 1,
        columnFields: Int = 1,
        backward: ByteArray = byteArrayOf(1, 7, 1, 0),
        subTileBlocks: Pair<Int, Int>? = null,
        subTileTagType: Int = 3,
        innerCrop: Boolean = false
    ): Wire {
        fun values(tag: Int, type: Int, vararg elements: Int): Field {
            val size = if (type == 3) 2 else 4
            val buffer = ByteBuffer.allocate(elements.size * size).order(order)
            elements.forEach { if (type == 3) buffer.putShort(it.toShort()) else buffer.putInt(it) }
            val count = if (type == 5 || type == 10) elements.size / 2 else elements.size
            return Field(tag, type, count, buffer.array())
        }
        fun shorts(tag: Int, vararg elements: Int) = values(tag, 3, *elements)
        val rowsPerStrip = if (packedDepth != null) 8 else 21
        // Write the concatenated fields in order. This builds the storage→logical order directly,
        // independently of the inverse division and remainder in the decoder.
        val ys = (0 until rowFields).flatMap { field -> (field until 21 step rowFields).toList() }
        val xs = (0 until columnFields).flatMap { field -> (field until 19 step columnFields).toList() }
        fun stored(x: Int, y: Int) = raw(xs.getOrElse(x) { x }, ys.getOrElse(y) { y })
        val blocks = if (tiled) {
            List(4) { tile ->
                val firstX = (tile % 2) * 16
                val firstY = (tile / 2) * 16
                if (subTileBlocks == null) {
                    IntArray(256) { i -> stored(firstX + i % 16, firstY + i / 16) }
                } else {
                    // Emit complete blocks in row order, with rows inside each block.
                    val (blockRows, blockColumns) = subTileBlocks
                    buildList {
                        for (top in 0 until 16 step blockRows) for (left in 0 until 16 step blockColumns) {
                            for (y in top until top + blockRows) for (x in left until left + blockColumns) {
                                add(stored(firstX + x, firstY + y))
                            }
                        }
                    }.toIntArray()
                }
            }
        } else {
            List((21 + rowsPerStrip - 1) / rowsPerStrip) { strip ->
                val start = strip * rowsPerStrip
                IntArray(19 * minOf(rowsPerStrip, 21 - start)) { stored(it % 19, start + it / 19) }
            }
        }
        val encoded = blocks.map { samples ->
            when {
                compressed -> losslessJpeg(samples, jpegComponents)
                packedDepth != null -> packRows(samples, if (tiled) 16 else 19, packedDepth)
                else -> ByteBuffer.allocate(samples.size * 2).order(order).apply {
                    samples.forEach { putShort(it.toShort()) }
                }.array()
            }
        }
        val offsetTag = if (tiled) 324 else 273
        val countTag = if (tiled) 325 else 279
        val model = "Tile fixture\u0000".toByteArray(Charsets.US_ASCII)
        val fields = (listOfNotNull(
            shorts(256, 19), shorts(257, 21), shorts(258, packedDepth ?: 16),
            shorts(266, 1).takeIf { packedDepth != null },
            shorts(259, if (compressed) 7 else 1), shorts(262, 32_803), shorts(274, 1),
            shorts(33_421, 2, 2), Field(33_422, 1, 4, byteArrayOf(0, 1, 1, 2)),
            Field(50_706, 1, 4, byteArrayOf(1, 7, 1, 0)), Field(50_708, 2, model.size, model),
            Field(50_707, 1, 4, backward).takeIf { rowFields != 1 || columnFields != 1 || subTileBlocks != null },
            subTileBlocks?.let { (rows, columns) -> values(50_974, subTileTagType, rows, columns) },
            shorts(50_719, 2, 3).takeIf { innerCrop },
            shorts(50_720, 15, 14).takeIf { innerCrop },
            shorts(50_975, rowFields).takeIf { rowFields != 1 },
            values(52_547, 4, columnFields).takeIf { columnFields != 1 },
            values(50_721, 10, 1, 1, 0, 1, 0, 1, 0, 1, 1, 1, 0, 1, 0, 1, 0, 1, 1, 1),
            values(50_728, 5, 1, 1, 1, 1, 1, 1), shorts(50_778, 21),
            values(50_829, 4, 1, 1, 20, 18),
            values(offsetTag, 4, *IntArray(encoded.size)),
            values(countTag, 4, *encoded.map { it.size }.toIntArray())
        ) + if (tiled) listOfNotNull(shorts(322, 16), values(323, 4, 16), shorts(278, 21).takeIf { extraStripTag })
            else listOf(shorts(278, rowsPerStrip))).sortedBy { it.tag }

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

    // Encode each row independently as a textual bit string. Set padding bits
    // to one so accidental carry into the next row alters the expected samples.
    private fun packRows(samples: IntArray, width: Int, depth: Int): ByteArray {
        val encoded = ByteArrayOutputStream()
        val mask = (1 shl depth) - 1
        for (first in samples.indices step width) {
            val bits = (first until first + width).joinToString("") {
                (samples[it] and mask).toString(2).padStart(depth, '0')
            }
            val padded = bits.padEnd((bits.length + 7) / 8 * 8, '1')
            for (bit in padded.indices step 8) encoded.write(padded.substring(bit, bit + 8).toInt(2))
        }
        return encoded.toByteArray()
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
