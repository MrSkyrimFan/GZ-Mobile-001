package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrecisionTiff16ReaderTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test fun embeddedXmpUsesThePrimaryDirectoryAndBoundsThePacket() {
        val file = temporaryFolder.newFile("embedded-xmp.tiff")
        fun read(bytes: ByteArray): ByteArray? {
            file.writeBytes(bytes)
            return PrecisionTiff16Reader.readEmbeddedXmp(file)
        }

        assertNull(read(fixture().bytes))
        for ((order, type) in listOf(ByteOrder.LITTLE_ENDIAN to 1, ByteOrder.BIG_ENDIAN to 7)) {
            for (packet in listOf("XMP!".encodeToByteArray(), "<packet>Embedded XMP</packet>".encodeToByteArray())) {
                val wire = fixture(order, xmp = Tag(700, type, packet.size, packet))
                assertArrayEquals(packet, read(wire.bytes))
                val frame = PrecisionTiff16Reader.read(wire.bytes.inputStream())
                assertEquals(sha256(wire.bytes), frame.identity.sha256)
                assertEquals(32_769, frame.sample(0, 0, 1))
            }
        }

        val count = RegularCatalogXmp.MAX_BYTES
        val maximumPacket = ByteArray(count) { ' '.code.toByte() }
        assertArrayEquals(maximumPacket, read(fixture(xmp = Tag(700, 1, count, maximumPacket)).bytes))
        val oversized = ByteArray(count + 1)
        val oversizedTiff = fixture(xmp = Tag(700, 1, oversized.size, oversized)).bytes
        assertThrows(PrecisionTiff16Reader.Unsupported::class.java) { read(oversizedTiff) }

        val packet = "<packet>Embedded XMP</packet>".encodeToByteArray()
        val wire = fixture(xmp = Tag(700, 7, packet.size, packet))
        val xmp = wire.entry(700)
        val malformed = listOf(
            wire.mutate { putShort(wire.entry(34_675), 700) },
            wire.mutate { putShort(xmp + 2, 2) },
            wire.mutate { putInt(xmp + 4, 0) },
            wire.mutate { putInt(xmp + 4, -1) },
            wire.mutate { putInt(xmp + 8, -1) },
            wire.mutate { putInt(xmp + 8, 177) },
            wire.mutate { putInt(xmp + 8, 176) },
            wire.mutate { putInt(xmp + 8, 76) },
            wire.mutate { putInt(xmp + 8, wire.data(34_675)) },
            wire.bytes.copyOf(wire.data(700) + packet.size - 1)
        )
        for (bytes in malformed) {
            assertThrows(PrecisionTiff16Reader.Malformed::class.java) { read(bytes) }
        }
    }

    @Test fun bigAndLittleEndianKeepEveryUnsignedSampleAcrossReversedStripOffsets() {
        val layouts = listOf(
            Triple(ByteOrder.LITTLE_ENDIAN, false, PrecisionTiff16.ColorSpace.SRGB),
            Triple(ByteOrder.BIG_ENDIAN, true, PrecisionTiff16.ColorSpace.DISPLAY_P3)
        )
        for ((order, alpha, space) in layouts) {
            val wire = fixture(order, alpha, space)
            val expectedSha = sha256(wire.bytes)
            val source = TrackingSource(wire.bytes)
            val frame = PrecisionTiff16Reader.read(source)
            assertEquals(PrecisionTiff16Reader.Info(2, 5, alpha, space), frame.info)
            assertEquals(RegularPrecisionSource.Identity(expectedSha, wire.bytes.size.toLong(), 2, 5), frame.identity)
            assertEquals(wire.bytes.size, source.length)
            assertEquals(1, source.eofReads)
            assertFalse(source.closed)
            wire.bytes.fill(0)

            val channels = if (alpha) 4 else 3
            for (y in 0..4) {
                for (x in 0..1) for (c in 0 until channels) {
                    assertEquals(wire.samples[(y * 2 + x) * channels + c], frame.sample(x, y, c))
                }
            }
            val row = FloatArray(2 * channels + 1) { -1f }
            frame.writeLinearRgbRow(0, row)
            // Independently pinned IEC inverse values for raw 0x8000, 0x8001 and 0xffff.
            assertArrayEquals(floatArrayOf(.2140482068f, .2140623331f, 1f), row.copyOfRange(0, 3), 1e-8f)
            if (alpha) assertEquals(0f, row[3], 0f)
            assertEquals(-1f, row.last(), 0f)
        }
    }

    @Test fun compressedStripsAndHorizontalPredictionPreserveSamplesAndOriginalIdentity() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            for ((compression, predictor) in listOf(8 to 2, 32_946 to 1, 5 to 2)) {
                val wire = compressedStripFixture(order, compression, predictor)
                val frame = PrecisionTiff16Reader.read(wire.bytes.inputStream())
                assertEquals(RegularPrecisionSource.Identity(sha256(wire.bytes), wire.bytes.size.toLong(), 2, 5),
                    frame.identity)
                for (y in 0..4) for (x in 0..1) for (channel in 0..3) {
                    assertEquals(wire.samples[(y * 2 + x) * 4 + channel], frame.sample(x, y, channel))
                }
            }
        }
        val trailing = compressedStripFixture(ByteOrder.LITTLE_ENDIAN, 8, 2, trailing = true)
        assertThrows(PrecisionTiff16Reader.Malformed::class.java) {
            PrecisionTiff16Reader.read(trailing.bytes.inputStream())
        }
        val untagged = compressedStripFixture(ByteOrder.LITTLE_ENDIAN, 8, 2, includeProfile = false)
        val assignment = assertThrows(PrecisionTiff16Reader.AssignmentRequired::class.java) {
            PrecisionTiff16Reader.Frame.read(untagged.bytes.inputStream(), {}, inspectUntagged = true)
        }
        assertEquals(sha256(untagged.bytes), assignment.identity.sha256)
        val brokenUntagged = compressedStripFixture(ByteOrder.LITTLE_ENDIAN, 8, 2, trailing = true, includeProfile = false)
        assertThrows(PrecisionTiff16Reader.Malformed::class.java) {
            PrecisionTiff16Reader.Frame.read(brokenUntagged.bytes.inputStream(), {}, inspectUntagged = true)
        }
    }

    @Test fun separateColorPlanesKeepExactSamplesAcrossEndianCompressionAndOrientation() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val inputs = listOf(fixture(order, alpha = false, planar = true), fixture(order, planar = true),
                compressedStripFixture(order, 8, 2, planar = true), compressedStripFixture(order, 5, 2, planar = true))
            for ((index, wire) in inputs.withIndex()) {
                val bytes = wire.mutate { putShort(wire.data(274), 6) }
                val frame = PrecisionTiff16Reader.read(bytes.inputStream())
                val channels = if (index == 0) 3 else 4
                assertEquals(RegularPrecisionSource.Identity(sha256(bytes), bytes.size.toLong(), 5, 2), frame.identity)
                assertEquals(channels == 4, frame.info.hasAlpha)
                val row = FloatArray(5 * channels)
                for (y in 0..1) {
                    frame.writeLinearRgbRow(y, row)
                    for (x in 0..4) {
                        val at = ((4 - x) * 2 + y) * channels
                        for (channel in 0 until channels) {
                            assertEquals(wire.samples[at + channel], frame.sample(x, y, channel))
                        }
                        if (channels == 4) assertEquals(wire.samples[at + 3] / 65_535f, row[x * channels + 3], 0f)
                    }
                }
            }
        }
        val incomplete = fixture(planar = true)
        assertThrows(PrecisionTiff16Reader.Malformed::class.java) {
            PrecisionTiff16Reader.read(incomplete.mutate { putInt(incomplete.entry(273) + 4, 11) }.inputStream())
        }
        assertThrows(PrecisionTiff16Reader.Malformed::class.java) {
            PrecisionTiff16Reader.read(incomplete.mutate {
                putInt(incomplete.data(273) + 4, getInt(incomplete.data(273)))
            }.inputStream())
        }
    }

    @Test fun readPackBitsRowsInStripsAndTilesWithoutCrossingTheirBounds() {
        val strip = compressedStripFixture(ByteOrder.LITTLE_ENDIAN, compression = 32_773, predictor = 1)
        val planarTile = tiledFixture(ByteOrder.BIG_ENDIAN, useDeflate = false, planar = true, packBits = true)
        for ((wire, width, height) in listOf(Triple(strip, 2, 5), Triple(planarTile, 19, 17))) {
            val frame = PrecisionTiff16Reader.read(wire.bytes.inputStream())
            assertEquals(width, frame.info.width)
            assertEquals(height, frame.info.height)
            for (y in 0 until height) for (x in 0 until width) for (channel in 0..3) {
                assertEquals(wire.samples[(y * width + x) * 4 + channel], frame.sample(x, y, channel))
            }
        }

        val firstStrip = ByteBuffer.wrap(strip.bytes).order(strip.order).getInt(strip.data(273))
        val malformed = listOf(
            strip.mutate { put(firstStrip, 16) }, // 17 literal bytes would cross the row.
            strip.mutate { put(firstStrip, -16) }, // The same crossing from a repeated-byte run.
            strip.mutate { putInt(strip.data(279), 1) }, // The no-op is not a complete row.
            compressedStripFixture(ByteOrder.LITTLE_ENDIAN, 32_773, 1, trailing = true).bytes
        )
        for (wire in malformed) {
            assertThrows(PrecisionTiff16Reader.Malformed::class.java) {
                PrecisionTiff16Reader.read(wire.inputStream())
            }
        }
    }

    @Test fun tiffLzwUsesEarlyWidthsAndResetsTheDictionary() {
        val expected = ByteArray(2_050) { index -> (index * 67).toByte() }
        val codes = buildList {
            add(256 to 9)
            expected.forEachIndexed { index, byte ->
                val width = when {
                    index < 254 -> 9
                    index < 766 -> 10
                    index < 1790 -> 11
                    else -> 12
                }
                add((byte.toInt() and 255) to width)
            }
            add(257 to 12)
        }
        val decoder = TiffLzw()
        fun decode(bytes: ByteArray, size: Int): ByteArray {
            return ByteArray(size).also { decoder.decode(bytes, 0, bytes.size, it, 0, it.size) {} }
        }
        assertArrayEquals(expected, decode(packTiffLzwCodes(codes), expected.size))

        val repeated = packTiffLzwCodes(listOf(
            256 to 9, 65 to 9, 258 to 9, 259 to 9, 256 to 9, 66 to 9, 257 to 9
        ))
        assertArrayEquals("AAAAAAB".encodeToByteArray(), decode(repeated, 7))
        for (size in listOf(6, 8)) {
            assertThrows(PrecisionTiff16Reader.Malformed::class.java) { decode(repeated, size) }
        }
        for (malformed in listOf(
            repeated + byteArrayOf(0),
            repeated.copyOf(repeated.size - 1),
            packTiffLzwCodes(listOf(65 to 9, 257 to 9)),
            packTiffLzwCodes(listOf(256 to 9, 65 to 9, 259 to 9, 257 to 9))
        )) {
            assertThrows(PrecisionTiff16Reader.Malformed::class.java) { decode(malformed, 7) }
        }
    }

    @Test fun associatedAlphaUnmultipliesEncodedRgbBeforeWorkingTransfer() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val wire = fixture(order, alpha = true)
            val media = wire.mutate {
                putShort(wire.data(338), 1)
                position(84) // Second pixel of the first stored row.
                intArrayOf(8_192, 16_384, 32_768, 32_768).forEach { putShort(it.toShort()) }
                position(92) // First pixel of the second stored row.
                intArrayOf(32_768, 0, 16_384, 16_384).forEach { putShort(it.toShort()) }
            }
            val frame = PrecisionTiff16Reader.read(media.inputStream())
            assertEquals(RegularPrecisionSource.Identity(sha256(media), media.size.toLong(), 2, 5),
                frame.identity)
            assertEquals(32_768, frame.sample(0, 0, 0))
            val row = FloatArray(8)
            frame.writeLinearRgbRow(0, row)
            // Alpha zero has no recoverable color. The second pixel stores one-quarter,
            // one-half and full encoded color at 32768/65535 alpha.
            assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f, .05087609f, .21404114f, 1f, .5000076f), row, 1e-7f)
            frame.writeLinearRgbRow(1, row)
            // The TIFF representation also allows an encoded component above one.
            assertArrayEquals(floatArrayOf(4.953846f, 0f, 1f, .2500038f), row.copyOfRange(0, 4), 1e-6f)
        }
    }

    @Test fun tiledTiffKeepsRowsAndOrientationAcrossThePaddedEdgeTiles() {
        for ((order, useDeflate, planar) in listOf(Triple(ByteOrder.LITTLE_ENDIAN, false, false),
            Triple(ByteOrder.BIG_ENDIAN, true, false), Triple(ByteOrder.LITTLE_ENDIAN, false, true),
            Triple(ByteOrder.BIG_ENDIAN, true, true))) {
            val wire = tiledFixture(order, useDeflate, planar = planar)
            for (orientation in listOf(1, 2, 6)) {
                val bytes = wire.mutate { putShort(wire.data(274), orientation.toShort()) }
                val frame = PrecisionTiff16Reader.read(bytes.inputStream())
                val width = if (orientation == 6) 17 else 19
                val height = if (orientation == 6) 19 else 17
                assertEquals(PrecisionTiff16Reader.Info(width, height, true, PrecisionTiff16.ColorSpace.SRGB),
                    frame.info)
                assertEquals(RegularPrecisionSource.Identity(sha256(bytes), bytes.size.toLong(), width, height),
                    frame.identity)
                val row = FloatArray(width * 4)
                for (y in 0 until height) {
                    frame.writeLinearRgbRow(y, row)
                    for (x in 0 until width) {
                        val stored = when (orientation) {
                            2 -> y * 19 + (18 - x)
                            6 -> (16 - x) * 19 + y
                            else -> y * 19 + x
                        } * 4
                        for (channel in 0..3) {
                            assertEquals(wire.samples[stored + channel], frame.sample(x, y, channel))
                        }
                        assertEquals(wire.samples[stored + 3] / 65_535f, row[x * 4 + 3], 0f)
                    }
                }
            }
        }
    }

    @Test fun malformedTileGridsAndPayloadsAreRejectedBeforePublishingAFrame() {
        val wire = tiledFixture(ByteOrder.LITTLE_ENDIAN, useDeflate = false)
        val malformed = listOf(
            wire.mutate { putShort(wire.data(322), 15) },
            wire.mutate { putShort(wire.entry(322), 278) },
            wire.mutate { putInt(wire.entry(324) + 4, 3) },
            wire.mutate { putInt(wire.data(324) + 4, getInt(wire.data(324))) },
            wire.mutate { putInt(wire.data(325) + 4, getInt(wire.data(325) + 4) - 8) },
            wire.bytes.copyOf(wire.bytes.size - 1)
        )
        for (bytes in malformed) {
            assertThrows(PrecisionTiff16Reader.Malformed::class.java) {
                PrecisionTiff16Reader.read(bytes.inputStream())
            }
        }
        val trailing = tiledFixture(ByteOrder.BIG_ENDIAN, useDeflate = true, trailing = true)
        assertThrows(PrecisionTiff16Reader.Malformed::class.java) {
            PrecisionTiff16Reader.read(trailing.bytes.inputStream())
        }
    }

    @Test fun allEightOrientationsMapExactRgbaAcrossReversedStrips() {
        val wire = fixture(ByteOrder.BIG_ENDIAN, alpha = true)
        val expected = listOf(
            intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9),
            intArrayOf(1, 0, 3, 2, 5, 4, 7, 6, 9, 8),
            intArrayOf(9, 8, 7, 6, 5, 4, 3, 2, 1, 0),
            intArrayOf(8, 9, 6, 7, 4, 5, 2, 3, 0, 1),
            intArrayOf(0, 2, 4, 6, 8, 1, 3, 5, 7, 9),
            intArrayOf(8, 6, 4, 2, 0, 9, 7, 5, 3, 1),
            intArrayOf(9, 7, 5, 3, 1, 8, 6, 4, 2, 0),
            intArrayOf(1, 3, 5, 7, 9, 0, 2, 4, 6, 8)
        )
        for ((index, order) in expected.withIndex()) {
            val bytes = wire.mutate { putShort(wire.entry(274) + 8, (index + 1).toShort()) }
            val frame = PrecisionTiff16Reader.read(bytes.inputStream())
            val width = if (index < 4) 2 else 5
            val height = if (index < 4) 5 else 2
            assertEquals(RegularPrecisionSource.Identity(sha256(bytes), bytes.size.toLong(), width, height),
                frame.identity)
            val row = FloatArray(width * 4)
            for (y in 0 until height) {
                frame.writeLinearRgbRow(y, row)
                for (x in 0 until width) {
                    val stored = order[y * width + x] * 4
                    for (channel in 0..3) assertEquals(wire.samples[stored + channel], frame.sample(x, y, channel))
                    assertEquals(wire.samples[stored + 3] / 65_535f, row[x * 4 + 3], 0f)
                }
            }
        }
    }

    @Test fun readsBothWorkingProfilesAndPreservesWriterBytesOnNeutralRoundTrip() {
        for (space in PrecisionTiff16.ColorSpace.entries) {
            val profile = PrecisionWorkingProfiles.bytes(space)
            val first = FloatArray(4)
            val bytes = ByteArrayOutputStream()
            assertEquals(space, PrecisionTiff16.workingProfileColorSpace(profile))
            PrecisionTiff16.writeLinearRgb(1, 1, bytes, space, profile, hasAlpha = true) { _, row ->
                floatArrayOf(.2140482068f, .2140623331f, .2140764445f, 32_769f / 65_535f).copyInto(row)
            }
            val wire = bytes.toByteArray()
            val expectedSha = if (space == PrecisionTiff16.ColorSpace.SRGB)
                "13af588ff7fefc6097742bc6dfa437e2bfe64d7c30f719c4f78f8a8f8ecfb6e8"
            else "c72d253d06db3f64e9b46da4edb6e24b62b00d5ff381ad5ac6f43a9540432116"
            assertEquals(expectedSha, sha256(wire))
            val frame = PrecisionTiff16Reader.read(wire.inputStream())
            assertEquals(space, frame.info.colorSpace)
            frame.writeLinearRgbRow(0, first)
            val reencoded = ByteArrayOutputStream()
            PrecisionTiff16.writeLinearRgb(1, 1, reencoded, space, profile, hasAlpha = true) { _, row ->
                first.copyInto(row)
            }
            assertArrayEquals(wire, reencoded.toByteArray())
            assertEquals(sha256(wire), frame.identity.sha256)
            assertArrayEquals(intArrayOf(32_768, 32_769, 32_770, 32_769),
                IntArray(4) { frame.sample(0, 0, it) })
        }
    }

    @Test fun unreferencedBytesAffectTheExactIdentityAndReferencedBytesRemainStrict() {
        val wire = fixture()
        val changedUnused = wire.mutate {
            put(9, 11)
            put(wire.bytes.lastIndex, 97)
        }
        val a = PrecisionTiff16Reader.read(wire.bytes.inputStream())
        val b = PrecisionTiff16Reader.read(changedUnused.inputStream())
        assertEquals(a.info, b.info)
        assertNotEquals(a.identity.sha256, b.identity.sha256)
        assertEquals(a.identity.byteLength, b.identity.byteLength)
        assertEquals(sha256(changedUnused), b.identity.sha256)
        assertEquals(a.sample(1, 4, 2), b.sample(1, 4, 2))
        val noTrailer = wire.bytes.copyOf(wire.profileEnd)
        assertEquals(a.info, PrecisionTiff16Reader.read(noTrailer.inputStream()).info)
        val malformed = listOf(
            wire.bytes.copyOf(wire.profileEnd - 1),
            wire.mutate { putInt(4, Int.MAX_VALUE) },
            wire.mutate { putInt(4, 177) },
            wire.mutate { putShort(176, 0) },
            wire.mutate { putShort(wire.entry(257), 256) },
            wire.mutate { putInt(wire.entry(258) + 4, -1) },
            wire.mutate { putInt(wire.entry(273) + 4, 2) },
            wire.mutate { putInt(wire.data(273), -1) },
            wire.mutate { putInt(wire.data(273) + 4, getInt(wire.data(273))) },
            wire.mutate { putInt(wire.data(273), 176) },
            wire.mutate { putInt(wire.data(273), wire.data(34_675)) },
            wire.mutate { putInt(wire.data(279), 1) },
            wire.mutate { putInt(wire.entry(278) + 8, 0) },
            wire.mutate { putInt(wire.entry(283) + 8, wire.data(282) + 2) },
            wire.mutate { putInt(wire.data(282) + 4, 0) },
            wire.mutate { put(wire.data(305) + 7, 10) },
            wire.mutate { putShort(wire.entry(34_675) + 2, 2) }
        )
        for ((index, bytes) in malformed.withIndex()) {
            assertThrows("Malformed TIFF " + index, PrecisionTiff16Reader.Malformed::class.java) {
                PrecisionTiff16Reader.read(bytes.inputStream())
            }
        }
    }

    @Test fun rejectsUnsupportedColorSampleAndDirectoryModesBeforePublishingAFrame() {
        val wire = fixture()
        val rgb = fixture(alpha = false)
        val invalid = listOf(
            wire.mutate { putShort(2, 43) }, // BigTIFF.
            wire.mutate { putShort(176, 65) }, // IFD budget.
            wire.mutate { putInt(wire.nextIfd, 176) },
            wire.mutate { putInt(wire.entry(256) + 8, 1_401) },
            wire.mutate { putShort(wire.data(258), 8) },
            wire.mutate { putShort(wire.entry(259) + 8, 7) }, // JPEG.
            wire.mutate { putShort(wire.entry(262) + 8, 5) }, // CMYK.
            wire.mutate { putShort(wire.entry(266) + 8, 2) },
            wire.mutate { putShort(wire.entry(274) + 8, 9) },
            wire.mutate { putShort(wire.entry(284) + 8, 3) }, // Unknown sample layout.
            wire.mutate { putShort(wire.data(339), 3) }, // Float.
            wire.mutate { putShort(wire.entry(338) + 8, 0) }, // Unspecified alpha.
            rgb.mutate { putShort(rgb.entry(339), 338) }, // Extra samples on RGB.
            wire.mutate { putShort(wire.entry(305), 301) }, // Conflicting TIFF transfer function.
            wire.mutate { putInt(wire.data(34_675) + 16, 0x47524159) }, // GRAY ICC.
            fixture(includeProfile = false).bytes
        )
        for ((index, bytes) in invalid.withIndex()) {
            assertThrows("Unsupported TIFF " + index, PrecisionTiff16Reader.Unsupported::class.java) {
                PrecisionTiff16Reader.read(bytes.inputStream())
            }
        }
    }

    @Test fun inputCapEofAndCancellationPreserveBorrowedStreamsAndCompleteRows() {
        var consumed = 0
        var maximumRead = 0
        var closed = false
        val endless = object : InputStream() {
            override fun read(): Int {
                consumed++
                return 0
            }

            override fun read(bytes: ByteArray, offset: Int, requested: Int): Int {
                maximumRead = maxOf(maximumRead, requested)
                bytes.fill(0, offset, offset + requested)
                consumed += requested
                return requested
            }

            override fun close() { closed = true }
        }
        assertThrows(PrecisionTiff16Reader.Unsupported::class.java) { PrecisionTiff16Reader.read(endless) }
        assertEquals(PrecisionTiff16Reader.MAX_SOURCE_BYTES + 1, consumed)
        assertEquals(16 * 1024, maximumRead)
        assertFalse(closed)

        val wire = fixture()
        val source = TrackingSource(wire.bytes)
        val cancel = CancellationException("Superseded TIFF import")
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            PrecisionTiff16Reader.read(source) { if (source.eofReads != 0) throw cancel }
        })
        assertEquals(wire.bytes.size, source.length)
        assertFalse(source.closed)

        val frame = PrecisionTiff16Reader.read(wire.bytes.inputStream())
        val row = FloatArray(8) { -1f }
        var checks = 0
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            frame.writeLinearRgbRow(4, row) { if (++checks == 3) throw cancel }
        })
        assertArrayEquals(FloatArray(8) { -1f }, row, 0f)
        assertThrows(IllegalArgumentException::class.java) { frame.sample(2, 0, 0) }
    }

    private data class Tag(val id: Int, val type: Int, val count: Int, val bytes: ByteArray)
    private data class Position(val entry: Int, val data: Int)

    private data class Fixture(
        val bytes: ByteArray,
        val order: ByteOrder,
        val positions: Map<Int, Position>,
        val samples: IntArray,
        val nextIfd: Int,
        val profileEnd: Int
    ) {
        fun entry(tag: Int): Int = positions.getValue(tag).entry

        fun data(tag: Int): Int = positions.getValue(tag).data

        fun mutate(edit: ByteBuffer.() -> Unit): ByteArray =
            bytes.copyOf().also { ByteBuffer.wrap(it).order(order).apply(edit) }
    }

    private fun compressedStripFixture(
        order: ByteOrder, compression: Int, predictor: Int,
        trailing: Boolean = false, includeProfile: Boolean = true, planar: Boolean = false
    ): Fixture {
        val raw = fixture(order, includeProfile = includeProfile, predictor = predictor, planar = planar)
        val components = if (planar) 1 else 4
        val strips = List(if (planar) 12 else 3) { strip ->
            val first = strip % 3 * 2
            val plane = strip / 3
            val rows = minOf(2, 5 - first)
            val payload = ByteBuffer.allocate(rows * 2 * components * 2).order(order)
            for (y in first until first + rows) {
                for (x in 0..1) for (component in 0 until components) {
                    val at = (y * 2 + x) * 4 + plane + component
                    val previous = if (predictor == 2 && x > 0) raw.samples[at - 4] else 0
                    payload.putShort((raw.samples[at] - previous).toShort())
                }
            }
            if (compression == 32_773) {
                val packed = packRows(payload.array(), 2 * components * 2)
                if (trailing && strip == 2) packed + byteArrayOf(0x0a) else packed
            } else if (compression == 5) {
                val codes = listOf(256 to 9) +
                    payload.array().map { (it.toInt() and 255) to 9 } + (257 to 9)
                if (trailing && strip == 2) packTiffLzwCodes(codes) + byteArrayOf(0x0a)
                else packTiffLzwCodes(codes)
            } else {
                val bytes = ByteArrayOutputStream()
                DeflaterOutputStream(bytes).use { it.write(payload.array()) }
                if (trailing && strip == 2) bytes.write(0x0a)
                bytes.toByteArray()
            }
        }
        val encoded = raw.bytes.copyOf(raw.bytes.size + strips.sumOf { it.size })
        val out = ByteBuffer.wrap(encoded).order(order)
        out.putShort(raw.data(259), compression.toShort())
        fun value(tag: Int, index: Int, sample: Int) {
            if (order == ByteOrder.BIG_ENDIAN) out.putShort(raw.data(tag) + index * 2, sample.toShort())
            else out.putInt(raw.data(tag) + index * 4, sample)
        }
        var cursor = raw.bytes.size
        for ((index, data) in strips.withIndex()) {
            value(273, index, cursor)
            value(279, index, data.size)
            data.copyInto(encoded, cursor)
            cursor += data.size
        }
        return raw.copy(bytes = encoded)
    }

    private fun packRows(raw: ByteArray, rowBytes: Int): ByteArray = ByteArrayOutputStream().use { encoded ->
        for (start in raw.indices step rowBytes) {
            val end = start + rowBytes
            encoded.write(128)
            var cursor = start
            while (cursor < end) {
                val repeated = cursor + 1 < end && raw[cursor] == raw[cursor + 1]
                encoded.write(if (repeated) 255 else 0)
                encoded.write(raw[cursor].toInt())
                cursor += if (repeated) 2 else 1
            }
        }
        encoded.toByteArray()
    }

    private fun packTiffLzwCodes(codes: List<Pair<Int, Int>>): ByteArray {
        val bits = codes.sumOf { it.second }
        val result = ByteArray((bits + 7) / 8)
        var offset = 0
        for ((code, width) in codes) {
            for (shift in width - 1 downTo 0) {
                val bit = code ushr shift and 1
                val index = offset / 8
                result[index] = (result[index].toInt() or (bit shl (7 - offset % 8))).toByte()
                offset++
            }
        }
        return result
    }

    private fun tiledFixture(
        order: ByteOrder, useDeflate: Boolean, trailing: Boolean = false, planar: Boolean = false,
        packBits: Boolean = false
    ): Fixture {
        val width = 19
        val height = 17
        val samples = IntArray(width * height * 4) { (it * 9973) and 65_535 }
        val components = if (planar) 1 else 4
        val tiles = List(if (planar) 16 else 4) { index ->
            val tile = index % 4
            val plane = index / 4
            val payload = ByteBuffer.allocate(16 * 16 * components * 2).order(order)
            for (row in 0 until 16) {
                val y = tile / 2 * 16 + row
                val previous = IntArray(4)
                for (column in 0 until 16) {
                    val x = tile % 2 * 16 + column
                    for (channel in plane until plane + components) {
                        val sample = if (x < width && y < height) samples[(y * width + x) * 4 + channel] else 0x7abc
                        val encoded = if (useDeflate) sample - previous[channel] else sample
                        payload.putShort(encoded.toShort())
                        previous[channel] = sample
                    }
                }
            }
            if (useDeflate) {
                val bytes = ByteArrayOutputStream()
                DeflaterOutputStream(bytes).use { it.write(payload.array()) }
                if (trailing && tile == 3) bytes.write(42)
                bytes.toByteArray()
            } else if (packBits) packRows(payload.array(), 16 * components * 2)
            else payload.array()
        }
        val tileOffsets = IntArray(tiles.size)
        val directoryOffset = 8
        val output = ByteBuffer.allocate(tiles.sumOf { it.size } + 2048).order(order)
        val marker = if (order == ByteOrder.LITTLE_ENDIAN) 0x49.toByte() else 0x4d.toByte()
        output.put(marker).put(marker).putShort(42).putInt(directoryOffset)
        var cursor = 1024
        for (index in tiles.indices.reversed()) {
            tileOffsets[index] = cursor
            output.position(cursor)
            output.put(tiles[index])
            cursor += tiles[index].size
        }
        fun shorts(vararg values: Int) =
            ByteBuffer.allocate(values.size * 2).order(order).apply { values.forEach { putShort(it.toShort()) } }.array()
        fun longs(vararg values: Int) =
            ByteBuffer.allocate(values.size * 4).order(order).apply { values.forEach { putInt(it) } }.array()
        fun short(tag: Int, value: Int) = Tag(tag, 3, 1, shorts(value))
        val profile = PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.SRGB)
        val fields = listOf(
            short(256, width), short(257, height), Tag(258, 3, 4, shorts(16, 16, 16, 16)),
            short(259, if (useDeflate) 8 else if (packBits) 32_773 else 1),
            short(262, 2), short(274, 1), short(277, 4),
            short(284, if (planar) 2 else 1), short(317, if (useDeflate) 2 else 1), short(322, 16), short(323, 16),
            Tag(324, 4, tiles.size, longs(*tileOffsets)),
            Tag(325, 4, tiles.size, longs(*tiles.map { it.size }.toIntArray())),
            short(338, 2), Tag(34_675, 7, profile.size, profile)
        )
        output.putShort(directoryOffset, fields.size.toShort())
        val nextIfd = directoryOffset + 2 + fields.size * 12
        var valueOffset = nextIfd + 4
        val positions = fields.mapIndexed { index, field ->
            val entry = directoryOffset + 2 + index * 12
            output.position(entry)
            output.putShort(field.id.toShort()).putShort(field.type.toShort()).putInt(field.count)
            val data = if (field.bytes.size <= 4) entry + 8 else {
                output.putInt(valueOffset)
                valueOffset.also { valueOffset += (field.bytes.size + 1) / 2 * 2 }
            }
            output.position(data)
            output.put(field.bytes)
            field.id to Position(entry, data)
        }.toMap()
        check(valueOffset < tileOffsets.last())
        return Fixture(output.array().copyOf(cursor), order, positions, samples, nextIfd, valueOffset)
    }

    // Hand-encoded TIFF with IFD after image, physical strip order 1, 0, 2 and odd last strip offset.
    private fun fixture(
        order: ByteOrder = ByteOrder.LITTLE_ENDIAN,
        alpha: Boolean = true,
        space: PrecisionTiff16.ColorSpace = PrecisionTiff16.ColorSpace.SRGB,
        includeProfile: Boolean = true,
        xmp: Tag? = null,
        predictor: Int? = null,
        planar: Boolean = false
    ): Fixture {
        val width = 2
        val height = 5
        val channels = if (alpha) 4 else 3
        val stripOffsets = if (planar) IntArray(channels * 3) { 24 + (channels * 3 - 1 - it) * 10 }
            else intArrayOf(76, 24, 119)
        val rowBytes = width * (if (planar) 1 else channels) * 2
        val stripLengths = IntArray(stripOffsets.size) { if (it % 3 == 2) rowBytes else rowBytes * 2 }
        val output = ByteBuffer.allocate(2048 + (xmp?.bytes?.size ?: 0)).order(order)
        val marker = if (order == ByteOrder.LITTLE_ENDIAN) 0x49.toByte() else 0x4d.toByte()
        output.put(marker).put(marker).putShort(42).putInt(176)
        val samples = IntArray(width * height * channels) { (it * 9973) and 65_535 }
        intArrayOf(32_768, 32_769, 65_535, 0).copyInto(samples)
        if (planar) {
            for (channel in 0 until channels) for (y in 0 until height) {
                output.position(stripOffsets[channel * 3 + y / 2] + (y % 2) * rowBytes)
                for (x in 0 until width) output.putShort(samples[(y * width + x) * channels + channel].toShort())
            }
        } else {
            for (y in 0 until height) {
                output.position(stripOffsets[y / 2] + (y % 2) * rowBytes)
                for (i in 0 until width * channels) output.putShort(samples[y * width * channels + i].toShort())
            }
        }
        fun shorts(vararg values: Int): ByteArray = ByteBuffer.allocate(values.size * 2).order(order).apply {
            values.forEach { putShort(it.toShort()) }
        }.array()
        fun longs(vararg values: Int): ByteArray = ByteBuffer.allocate(values.size * 4).order(order).apply {
            values.forEach { putInt(it) }
        }.array()
        fun short(tag: Int, value: Int) = Tag(tag, 3, 1, shorts(value))
        fun wide(tag: Int, vararg values: Int): Tag = if (order == ByteOrder.BIG_ENDIAN)
            Tag(tag, 3, values.size, shorts(*values)) else Tag(tag, 4, values.size, longs(*values))
        val profile = PrecisionWorkingProfiles.bytes(space)
        val tags = (listOf(
            wide(256, width), wide(257, height), Tag(258, 3, channels, shorts(*IntArray(channels) { 16 })),
            short(259, 1), short(262, 2), short(266, 1), wide(273, *stripOffsets), short(274, 1),
            short(277, channels), wide(278, 2), wide(279, *stripLengths),
            Tag(282, 5, 1, longs(300, 1)), Tag(283, 5, 1, longs(300, 1)),
            short(284, if (planar) 2 else 1), short(296, 2),
            Tag(305, 2, 8, byteArrayOf(70, 105, 120, 116, 117, 114, 101, 0)),
            Tag(339, 3, channels, shorts(*IntArray(channels) { 1 }))
        ) + listOfNotNull(
            if (alpha) short(338, 2) else null,
            predictor?.let { short(317, it) },
            if (includeProfile) Tag(34_675, 7, profile.size, profile) else null,
            xmp
        )).sortedBy { it.id }
        output.putShort(176, tags.size.toShort())
        val nextIfd = 178 + tags.size * 12
        var ahead = nextIfd + 4
        val positions = mutableMapOf<Int, Position>()
        for ((i, tag) in tags.withIndex()) {
            val entry = 178 + i * 12
            output.position(entry)
            output.putShort(tag.id.toShort()).putShort(tag.type.toShort()).putInt(tag.count)
            val data = when {
                tag.bytes.size <= 4 -> entry + 8
                tag.id == 283 -> positions.getValue(282).data
                else -> ahead.also { ahead += (tag.bytes.size + 1) / 2 * 2 }
            }
            if (tag.bytes.size > 4) output.putInt(data)
            output.position(data)
            output.put(tag.bytes)
            positions[tag.id] = Position(entry, data)
        }
        return Fixture(output.array().copyOf(ahead + 5), order, positions, samples, nextIfd, ahead)
    }

    private class TrackingSource(private val data: ByteArray) : InputStream() {
        var length = 0
            private set
        var eofReads = 0
            private set
        var closed = false
            private set

        override fun read(): Int {
            if (length < data.size) return data[length++].toInt() and 255
            eofReads++
            return -1
        }

        override fun read(bytes: ByteArray, offset: Int, requested: Int): Int {
            if (length == data.size) {
                eofReads++
                return -1
            }
            val amount = minOf(7, data.size - length, requested)
            data.copyInto(bytes, offset, length, length + amount)
            length += amount
            return amount
        }

        override fun close() { closed = true }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
