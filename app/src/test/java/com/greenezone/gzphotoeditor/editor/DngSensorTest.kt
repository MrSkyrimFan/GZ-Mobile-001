package com.greenezone.gzphotoeditor.editor

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DngSensorTest {
    @Test fun bothByteOrdersAndEveryBayerPhaseDecodeActiveSensorStrips() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            for (pattern in listOf("RGGB", "GRBG", "GBRG", "BGGR")) {
                val fixture = fixture(order, pattern)
                val frame = DngSensor.decode(fixture.bytes)
                val metadata = frame.metadata
                assertEquals(order, metadata.byteOrder)
                assertEquals("1.7.1.0", metadata.version)
                assertEquals("1.0.0.0", metadata.backwardVersion)
                assertEquals("Independent Bayer", metadata.uniqueCameraModel)
                assertEquals(7, metadata.storedWidth)
                assertEquals(7, metadata.storedHeight)
                assertEquals(DngSensor.ActiveArea(1, 1, 6, 6), metadata.activeArea)
                assertEquals(DngSensor.BayerPattern.valueOf(pattern), metadata.bayer)
                assertEquals(1_024, metadata.whiteLevel)
                assertEquals(listOf(64.0, 128.0, 192.0, 256.0), metadata.blackLevels)
                assertEquals(listOf(.5, 1.0, .75), metadata.asShotNeutral)
                assertEquals(listOf(1.0, -.125, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0), metadata.colorMatrix1)
                assertEquals(21, metadata.calibrationIlluminant1)

                val expected = FloatArray(15) { if (it % 3 == 2) 1f else .5f }
                for (y in 0 until 5) {
                    for (x in 0 until 5) {
                        val phase = (y % 2) * 2 + x % 2
                        val normal = when (pattern[phase]) {
                            'R' -> .25f
                            'G' -> .5f
                            else -> .75f
                        }
                        val raw = intArrayOf(64, 128, 192, 256)[phase] + (768 * normal).toInt()
                        assertEquals(raw, frame.rawSample(x, y))
                        assertEquals(normal, frame.linearSample(x, y), 0f)
                    }
                    assertArrayEquals(expected, rgb(frame, y), 1e-7f)
                }
                assertTrue(fixture.stripOffsets[2] < fixture.stripOffsets[0])
            }
        }
    }

    @Test fun reconstructsNonconstantAxialAndDiagonalNeighborsAndPreservesSensorRange() {
        val overrides = mapOf(
            (2 to 1) to 288, (1 to 2) to 416, (3 to 2) to 608, (2 to 3) to 864,
            (1 to 1) to 352, (3 to 1) to 448, (1 to 3) to 832, (3 to 3) to 928
        )
        val frame = DngSensor.decode(fixture(overrides = overrides).bytes)
        // Center R=.25, four axial G average .50, four diagonal B average .50.
        assertArrayEquals(floatArrayOf(.5f, .5f, 2f / 3f), rgb(frame, 2).copyOfRange(6, 9), 1e-7f)

        val limits = DngSensor.decode(fixture(overrides = mapOf((0 to 0) to 63, (1 to 1) to 1_100)).bytes)
        assertEquals(-1f / 768f, limits.linearSample(0, 0), 1e-9f)
        assertEquals(-1f / 384f, rgb(limits, 0)[0], 1e-9f)
        assertEquals(1f, limits.linearSample(1, 1), 0f)
        assertEquals(4f / 3f, rgb(limits, 1)[5], 1e-7f)
        // A corner reconstructs B using its single available diagonal, rather than padding the image.
        assertEquals(4f / 3f, rgb(limits, 0)[2], 1e-7f)
    }

    @Test fun rawSubIfdWinsOverAnUnrelatedEmbeddedPreviewAndOwnsInputBytes() {
        val first = fixture(preview = byteArrayOf(-1, 0, -1))
        val second = fixture(preview = byteArrayOf(0, -1, 0))
        assertFalse(first.bytes.contentEquals(second.bytes))
        val frame = DngSensor.decode(first.bytes)
        val alternative = DngSensor.decode(second.bytes)
        first.bytes.fill(0)
        for (y in 0 until frame.height) {
            assertArrayEquals(rgb(alternative, y), rgb(frame, y), 0f)
        }
        assertArrayEquals(floatArrayOf(.5f, .5f, 1f), rgb(frame, 0).copyOfRange(0, 3), 0f)
    }

    @Test fun defaultStripHeightAndBackwardVersionUseTheirTiffAndDngDefaults() {
        val single = fixture(rowsPerStrip = null, explicitBackwardVersion = false)
        val frame = DngSensor.decode(single.bytes)
        assertEquals(1, single.stripOffsets.size)
        assertEquals("1.7.0.0", frame.metadata.backwardVersion)
        assertEquals(256, frame.rawSample(4, 4))
        assertArrayEquals(floatArrayOf(.5f, .5f, 1f), rgb(frame, 4).copyOfRange(12, 15), 0f)
    }

    @Test fun rejectsMalformedIfdsOffsetsStripsAndCalibrationBeforeReturningAFrame() {
        val source = fixture(preview = byteArrayOf(-1, 0, -1))
        val rawOffsets = source.payload(273, raw = true)
        val stripBytes = source.payload(279, raw = true)
        val firstRawEntry = source.rawIfd + 2
        val cases = mapOf(
            "bad magic" to source.edit { putShort(2, 11) },
            "odd root offset" to source.edit { putInt(4, 9) },
            "unsigned root offset outside source" to source.edit { putInt(4, -1) },
            "truncated IFD" to source.bytes.copyOf(source.rawIfd + 3),
            "duplicate sorted tag" to source.edit { putShort(firstRawEntry + 12, getShort(firstRawEntry)) },
            "SubIFD self-reference" to source.edit { putInt(source.payload(330), 8) },
            "field offset outside source" to source.edit { putInt(source.entry(50_721) + 8, -8) },
            "unsigned field count overflow" to source.edit { putInt(source.entry(50_721) + 4, -1) },
            "wrong strip count" to source.edit { putInt(source.entry(273, raw = true) + 4, 2) },
            "strip offset outside source" to source.edit { putInt(rawOffsets, -1) },
            "overlapping strips" to source.edit { putInt(rawOffsets + 4, getInt(rawOffsets)) },
            "strip overlaps an IFD" to source.edit { putInt(rawOffsets, source.rawIfd) },
            "last strip has an extra row" to source.edit { putInt(stripBytes + 8, 28) },
            "truncated sensor payload" to source.bytes.copyOf(source.bytes.size - 1),
            "rows per strip zero" to source.edit { putInt(source.payload(278, raw = true), 0) },
            "inverted active area" to source.edit { putInt(source.payload(50_829, raw = true) + 8, 0) },
            "zero neutral denominator" to source.edit { putInt(source.payload(50_728) + 4, 0) },
            "zero neutral" to source.edit { putInt(source.payload(50_728), 0) },
            "unterminated camera model" to source.edit { put(source.payload(50_708) + 17, 65) },
            "white and max black coincide" to source.edit { putInt(source.payload(50_717, raw = true), 256) }
        )
        cases.forEach { (name, bytes) -> assertThrows(name, IOException::class.java) { DngSensor.decode(bytes) } }
    }

    @Test fun rejectsUnsupportedSensorModesAndDeclaredBudgetsBeforeDecodingPixels() {
        val source = fixture()
        val cases = mapOf(
            "BigTIFF" to source.edit { putShort(2, 43) },
            "oversize IFD" to source.edit { putShort(8, 129) },
            "oversize dimensions" to source.edit { putInt(source.payload(256), 1_401) },
            "image orientation" to source.edit { putShort(source.payload(274), 6) },
            "non-Bayer mosaic" to source.edit { put(source.payload(33_422), 1) },
            "non-16-bit sensor" to source.edit { putShort(source.payload(258), 12) },
            "compressed sensor" to source.edit { putShort(source.payload(259), 7) },
            "future DNG version" to source.edit { put(source.payload(50_706) + 1, 8) },
            "unsupported linearization table" to fixture(extraRaw = shorts(50_712, 1, 2)).bytes,
            "unsupported opcode" to fixture(extraRaw = datum(51_008, 7, 4, byteArrayOf(0, 0, 0, 0))).bytes,
            "unsupported row interleave" to fixture(extraRaw = shorts(50_975, 2)).bytes,
            "unsupported column interleave" to fixture(extraRaw = shorts(52_547, 2)).bytes
        )
        cases.forEach { (name, bytes) ->
            assertThrows(name, DngSensor.Unsupported::class.java) { DngSensor.decode(bytes) }
        }
        var callbacks = 0
        assertThrows(DngSensor.Unsupported::class.java) {
            DngSensor.decode(ByteArray(DngSensor.MAX_SOURCE_BYTES + 1)) { callbacks++ }
        }
        assertEquals(0, callbacks)
    }

    @Test fun cancellationCannotPublishAnIncompleteFrameOrRow() {
        val source = fixture()
        val cancel = CancellationException("The sensor request was superseded")
        var checked = 0
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            DngSensor.decode(source.bytes) { if (++checked == 8) throw cancel }
        })
        val frame = DngSensor.decode(source.bytes)
        val output = FloatArray(frame.width * 3 + 2) { -42f }
        checked = 0
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            frame.writeCameraRgbRow(2, output) { if (++checked == 3) throw cancel }
        })
        assertArrayEquals(FloatArray(output.size) { -42f }, output, 0f)
        frame.writeCameraRgbRow(2, output)
        assertEquals(.5f, output[0], 0f)
        assertEquals(-42f, output.last(), 0f)
    }

    @Test fun absentAndExplicitIdentityCalibrationAllowTheSameVerifiedSensorColor() {
        val explicit = fixture(extraCalibration = listOf(
            fractions(50_727, 5, 2, 2, 3, 3, 5, 5),
            identityMatrix(50_723),
            fractions(50_730, 10, 0, 2),
            fractions(51_109, 5, 0, 7)
        ))
        val default = DngSensor.decode(fixture().bytes)
        val identity = DngSensor.decode(explicit.bytes)
        assertSame(DngSensor.CalibrationSupport.Verified, default.metadata.calibrationSupport)
        assertSame(DngSensor.CalibrationSupport.Verified, identity.metadata.calibrationSupport)
        assertEquals(256, identity.rawSample(0, 0))
        val expected = FloatArray(15)
        val actual = FloatArray(15)
        val space = DngColorTransform.Space.LINEAR_DISPLAY_P3
        DngColorTransform.fromVerifiedFrame(default, space).writeLinearRgbRow(2, expected)
        DngColorTransform.fromVerifiedFrame(identity, space).writeLinearRgbRow(2, actual)
        assertArrayEquals(expected, actual, 0f)
    }

    @Test fun meaningfulOptionalProfileTransformsRejectOnlyCalibratedColor() {
        val cases = listOf(
            "AnalogBalance" to listOf(fractions(50_727, 5, 2, 1, 1, 1, 1, 1)),
            "CameraCalibration1" to listOf(fractions(50_723, 10,
                2, 1, 0, 1, 0, 1, 0, 1, 1, 1, 0, 1, 0, 1, 0, 1, 1, 1)),
            "ForwardMatrix" to listOf(identityMatrix(50_964)),
            "ForwardMatrix" to listOf(identityMatrix(52_532)),
            "More than one" to listOf(identityMatrix(50_722), shorts(50_779, 23)),
            "More than one" to listOf(identityMatrix(52_531), shorts(52_529, 24)),
            "profile exposure" to listOf(fractions(50_730, 10, -3, 4)),
            "profile exposure" to listOf(fractions(51_109, 5, 1, 3)),
            "Embedded or selected" to listOf(datum(50_934, 2, 9, "Portrait\u0000".toByteArray(Charsets.US_ASCII)))
        )
        for ((reason, tags) in cases) {
            val frame = DngSensor.decode(fixture(extraCalibration = tags).bytes)
            assertInspectable(frame)
            val support = frame.metadata.calibrationSupport as DngSensor.CalibrationSupport.Unsupported
            assertTrue(support.reason.contains(reason))
            val failure = assertThrows(DngSensor.Unsupported::class.java) {
                DngColorTransform.fromVerifiedFrame(frame, DngColorTransform.Space.LINEAR_SRGB)
            }
            assertEquals(support.reason, failure.message)
        }
    }

    @Test fun malformedOptionalProfileMetadataFailsClosedOnlyAtCalibratedBoundary() {
        val cases = listOf(
            fixture(extraCalibration = listOf(fractions(50_727, 5, 1, 0, 1, 1, 1, 1))).bytes,
            fixture(extraCalibration = listOf(shorts(50_727, 1, 1, 1))).bytes,
            fixture(extraCalibration = listOf(fractions(50_723, 10, 1, 1))).bytes,
            fixture(extraCalibration = listOf(fractions(50_964, 10, 1, 1))).bytes,
            fixture(extraCalibration = listOf(fractions(51_109, 5, 0, 0))).bytes,
            fixture(extraCalibration = listOf(fractions(50_729, 5, 3127, 10000, 3290, 10000))).bytes,
            fixture(preview = byteArrayOf(-1, 0, -1), extraRaw = identityMatrix(50_723)).bytes
        )
        cases.forEach { bytes ->
            val frame = DngSensor.decode(bytes)
            assertInspectable(frame)
            val support = frame.metadata.calibrationSupport as DngSensor.CalibrationSupport.Malformed
            val failure = assertThrows(DngSensor.Malformed::class.java) {
                DngColorTransform.fromVerifiedFrame(frame, DngColorTransform.Space.LINEAR_DISPLAY_P3)
            }
            assertEquals(support.reason, failure.message)
        }
    }

    private fun assertInspectable(frame: DngSensor.Frame) {
        assertEquals(256, frame.rawSample(0, 0))
        assertEquals(.25f, frame.linearSample(0, 0), 0f)
        assertArrayEquals(floatArrayOf(.5f, .5f, 1f), rgb(frame, 0).copyOfRange(0, 3), 1e-7f)
    }

    private fun identityMatrix(tag: Int): Entry =
        fractions(tag, 10, 1, 1, 0, 1, 0, 1, 0, 1, 1, 1, 0, 1, 0, 1, 0, 1, 1, 1)

    private fun rgb(frame: DngSensor.Frame, y: Int): FloatArray =
        FloatArray(frame.width * 3).also { frame.writeCameraRgbRow(y, it) }

    private data class Entry(val tag: Int, val type: Int, val count: Int, val content: (ByteOrder) -> ByteArray)

    private data class WireField(val entry: Int, val data: Int)

    private data class Fixture(
        val bytes: ByteArray,
        val order: ByteOrder,
        val root: Map<Int, WireField>,
        val raw: Map<Int, WireField>,
        val rawIfd: Int,
        val stripOffsets: List<Int>
    ) {
        private fun field(tag: Int, raw: Boolean): WireField =
            requireNotNull((if (raw) this.raw else root)[tag])

        fun entry(tag: Int, raw: Boolean = false): Int = field(tag, raw).entry
        fun payload(tag: Int, raw: Boolean = false): Int = field(tag, raw).data
        fun edit(patch: ByteBuffer.() -> Unit): ByteArray =
            bytes.copyOf().also { ByteBuffer.wrap(it).order(order).apply(patch) }
    }

    /** Independent fixture writer, with each integer value and its storage selected explicitly. */
    private fun fixture(
        order: ByteOrder = ByteOrder.LITTLE_ENDIAN,
        pattern: String = "RGGB",
        preview: ByteArray? = null,
        overrides: Map<Pair<Int, Int>, Int> = emptyMap(),
        rowsPerStrip: Int? = 3,
        explicitBackwardVersion: Boolean = true,
        extraRaw: Entry? = null,
        extraCalibration: List<Entry> = emptyList()
    ): Fixture {
        val rawRows = rowsPerStrip ?: 7
        val groups = (0 until 7).chunked(rawRows)
        val rawTags = listOf(
            longs(254, 0), longs(256, 7), longs(257, 7), shorts(258, 16),
            shorts(259, 1), shorts(262, 32_803), longs(273, *IntArray(groups.size)),
            shorts(274, 1), shorts(277, 1), longs(279, *groups.map { 14 * it.size }.toIntArray()),
            shorts(33_421, 2, 2), datum(33_422, 1, 4, pattern.map {
                when (it) {
                    'R' -> 0
                    'G' -> 1
                    else -> 2
                }.toByte()
            }.toByteArray()),
            shorts(50_713, 2, 2), shorts(50_714, 64, 128, 192, 256),
            longs(50_717, 1_024), longs(50_720, 5, 5), longs(50_829, 1, 1, 6, 6)
        ) + listOfNotNull(rowsPerStrip?.let { longs(278, it) }, extraRaw)
        val calibration = listOf(
            datum(50_706, 1, 4, byteArrayOf(1, 7, 1, 0)),
            datum(50_708, 2, 18, "Independent Bayer\u0000".toByteArray(Charsets.US_ASCII)),
            fractions(50_721, 10, 1, 1, -1, 8, 0, 1, 0, 1, 1, 1, 0, 1, 0, 1, 0, 1, 1, 1),
            fractions(50_728, 5, 1, 2, 1, 1, 3, 4),
            shorts(50_778, 21)
        ) + listOfNotNull(if (explicitBackwardVersion) datum(50_707, 1, 4, byteArrayOf(1, 0, 0, 0)) else null) +
            extraCalibration
        val rootTags = if (preview == null) rawTags + calibration else calibration + listOf(
            longs(254, 1), shorts(256, 2), shorts(257, 2), shorts(258, 8, 8, 8),
            shorts(259, 1), shorts(262, 2), longs(273, 0), shorts(274, 1),
            shorts(277, 3), longs(278, 2), longs(279, 12), longs(330, 0)
        )
        val rootIfd = 8
        val afterRootIfd = rootIfd + 2 + 12 * rootTags.size + 4
        val rawIfd = if (preview == null) rootIfd else afterRootIfd
        var nextData = if (preview == null) afterRootIfd else rawIfd + 2 + 12 * rawTags.size + 4
        val sink = ByteBuffer.allocate(4_096).order(order)
        sink.put(if (order == ByteOrder.LITTLE_ENDIAN) byteArrayOf(0x49, 0x49) else byteArrayOf(0x4d, 0x4d))
        sink.putShort(42)
        sink.putInt(rootIfd)

        fun append(bytes: ByteArray): Int {
            if (nextData % 2 != 0) nextData++
            val start = nextData
            sink.position(start)
            sink.put(bytes)
            nextData += bytes.size
            return start
        }

        fun directory(offset: Int, entries: List<Entry>): Map<Int, WireField> {
            sink.putShort(offset, entries.size.toShort())
            val result = mutableMapOf<Int, WireField>()
            entries.sortedBy { it.tag }.forEachIndexed { i, entry ->
                val field = offset + 2 + i * 12
                sink.putShort(field, entry.tag.toShort())
                sink.putShort(field + 2, entry.type.toShort())
                sink.putInt(field + 4, entry.count)
                val bytes = entry.content(order)
                val data = if (bytes.size <= 4) {
                    sink.position(field + 8)
                    sink.put(bytes)
                    field + 8
                } else append(bytes).also { sink.putInt(field + 8, it) }
                result[entry.tag] = WireField(field, data)
            }
            sink.putInt(offset + 2 + 12 * entries.size, 0)
            return result
        }

        val root = directory(rootIfd, rootTags)
        val raw = if (preview == null) root else directory(rawIfd, rawTags)
        if (preview != null) {
            sink.putInt(requireNotNull(root[330]).data, rawIfd)
            sink.putInt(requireNotNull(root[273]).data, append(ByteArray(12) { preview[it % 3] }))
        }

        val samples = IntArray(49) { 65_535 }
        for (y in 0 until 5) for (x in 0 until 5) {
            val phase = (y % 2) * 2 + x % 2
            val aboveBlack = when (pattern[phase]) {
                'R' -> 192
                'G' -> 384
                else -> 576
            }
            samples[(y + 1) * 7 + x + 1] = overrides[x to y] ?: ((phase + 1) * 64 + aboveBlack)
        }
        val offsets = IntArray(groups.size)
        for (i in groups.indices.reversed()) {
            val rows = groups[i]
            val bytes = ByteBuffer.allocate(rows.size * 14).order(order)
            for (y in rows) for (x in 0 until 7) bytes.putShort(samples[y * 7 + x].toShort())
            offsets[i] = append(bytes.array())
        }
        val offsetTable = requireNotNull(raw[273]).data
        offsets.forEachIndexed { index, offset -> sink.putInt(offsetTable + 4 * index, offset) }
        return Fixture(sink.array().copyOf(nextData), order, root, raw, rawIfd, offsets.toList())
    }

    private fun datum(tag: Int, type: Int, count: Int, bytes: ByteArray): Entry =
        Entry(tag, type, count) { bytes }

    private fun shorts(tag: Int, vararg values: Int): Entry = Entry(tag, 3, values.size) { order ->
        ByteBuffer.allocate(values.size * 2).order(order).apply {
            values.forEach { putShort(it.toShort()) }
        }.array()
    }

    private fun longs(tag: Int, vararg values: Int): Entry = Entry(tag, 4, values.size) { order ->
        ByteBuffer.allocate(values.size * 4).order(order).apply {
            values.forEach { putInt(it) }
        }.array()
    }

    private fun fractions(tag: Int, type: Int, vararg numeratorDenominator: Int): Entry =
        Entry(tag, type, numeratorDenominator.size / 2) { order ->
            ByteBuffer.allocate(numeratorDenominator.size * 4).order(order).apply {
                numeratorDenominator.forEach { putInt(it) }
            }.array()
        }
}
