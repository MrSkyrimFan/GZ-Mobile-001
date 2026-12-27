package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Random
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PrecisionPng16Test {
    @Test fun exposurePreservesAdjacentHighBitInputsAndStraightAlpha() {
        // The three red input codes all round to the same 8-bit code, 128.
        val samples = intArrayOf(
            32_768, 0, 65_535, 0,
            32_769, 1, 2_047, 32_769,
            32_770, 2_048, 65_535, 65_535
        )
        val input = fixture(header(width = 3, height = 1), unfiltered(3, 1, 4, samples), intent = 2)
        val (info, bytes) = develop(input, ev = 1f)
        assertEquals(PrecisionPng16.Info(3, 1, true, 2), info)
        val decoded = readOutput(bytes)
        assertEquals(3, decoded.width)
        assertEquals(1, decoded.height)
        assertEquals(16, decoded.depth)
        assertEquals(6, decoded.colorType)
        assertEquals(2, decoded.intent)
        // Independent sRGB transfer and 2x linear-light calculation, rounded once at 65535.
        assertArrayEquals(intArrayOf(
            44_947, 0, 65_535, 0,
            44_948, 2, 3_893, 32_769,
            44_950, 3_894, 65_535, 65_535
        ), decoded.samples)
    }

    @Test fun allFiltersAndSplitIdatRoundTripOpaqueSamplesExactly() {
        // Hand-encoded byte filters 0, 1, 2, 3 and 4, two 16-bit RGB pixels per row.
        val scanlines = hex("""
            00 00 ff 80 aa ff ff 80 01 02 00 00 10
            01 11 22 cc b0 01 02 df 4e 44 60 0e 38
            02 11 bf 34 fa 11 32 19 29 f5 10 bd c7
            03 9a 5d 12 df 4b 18 b9 92 15 d5 7e e7
            04 55 b2 10 cc 57 56 33 b9 de d1 2b bd
        """)
        val compressed = compress(scanlines)
        val input = assemble(listOf(
            header(width = 2, height = 5, colorType = 2),
            Chunk("cHRM", ints(31_270, 32_900, 64_000, 33_000, 30_000, 60_000, 15_000, 6_000)),
            Chunk("gAMA", ints(45_455)),
            srgb(3),
            Chunk("IDAT", compressed.copyOfRange(0, 1)),
            Chunk("IDAT", ByteArray(0)),
            Chunk("IDAT", compressed.copyOfRange(1, 5)),
            Chunk("IDAT", compressed.copyOfRange(5, compressed.size)),
            end
        ))
        val (info, output) = develop(input)
        assertEquals(PrecisionPng16.Info(2, 5, false, 3), info)
        val decoded = readOutput(output)
        assertEquals(2, decoded.colorType)
        assertArrayEquals(intArrayOf(
            0x00ff, 0x80aa, 0xffff, 0x8001, 0x0200, 0x0010,
            0x1122, 0xccb0, 0x0102, 0xf070, 0x1010, 0x0f3a,
            0x22e1, 0x00aa, 0x1234, 0x0999, 0x0520, 0xcc01,
            0xabcd, 0x1234, 0x5432, 0x1345, 0x20ff, 0x0e00,
            0x007f, 0x2200, 0xab88, 0x33fe, 0x00d0, 0x7fef
        ), decoded.samples)
    }

    @Test fun negativeExposureAndMultiChunkOutputRetainIndependentSamples() {
        val white = fixture(header(colorType = 2), unfiltered(1, 1, 3, intArrayOf(65_535, 0, 1)))
        val (_, dark) = develop(white, ev = -1f)
        assertArrayEquals(intArrayOf(48_192, 0, 1), readOutput(dark).samples)

        val width = 193
        val height = 127
        val random = Random(197L)
        val samples = IntArray(width * height * 4) { random.nextInt(65_536) }
        val input = fixture(header(width, height), unfiltered(width, height, 4, samples))
        val (_, output) = develop(input)
        val decoded = readOutput(output)
        assertTrue("High-entropy image must use more than one emitted IDAT chunk", decoded.idatCount > 1)
        assertArrayEquals(samples, decoded.samples)
    }

    @Test fun rejectsUnsupportedMetadataAndDimensionsBeforeWritingAnyOutput() {
        val row = unfiltered(1, 1, 4, intArrayOf(0x2222, 0x8000, 0x7fff, 65_535))
        val data = Chunk("IDAT", compress(row))
        val basic = header()
        fun input(vararg chunks: Chunk) = assemble(chunks.toList())
        val cases = mapOf(
            "missing sRGB" to input(basic, data, end),
            "duplicate sRGB" to input(basic, srgb(), srgb(), data, end),
            "sRGB intent out of range" to input(basic, srgb(4), data, end),
            "sRGB after IDAT" to input(basic, srgb(), data, srgb(), end),
            "gAMA after IDAT" to input(basic, srgb(), data, Chunk("gAMA", ints(45_455)), end),
            "conflicting gamma" to input(basic, srgb(), Chunk("gAMA", ints(100_000)), data, end),
            "conflicting chromaticities" to input(basic, srgb(), Chunk("cHRM", ByteArray(32)), data, end),
            "embedded profile" to input(basic, srgb(), Chunk("iCCP", ByteArray(0)), data, end),
            "HDR profile" to input(basic, srgb(), Chunk("cICP", byteArrayOf(9, 16, 0, 1)), data, end),
            "orientation metadata" to input(basic, srgb(), Chunk("eXIf", ByteArray(0)), data, end),
            "color key transparency" to input(basic, srgb(), Chunk("tRNS", ByteArray(6)), data, end),
            "animation" to input(basic, srgb(), Chunk("acTL", ints(1, 0)), data, end),
            "grayscale" to input(header(colorType = 0), srgb(), data, end),
            "8-bit" to input(header(depth = 8), srgb(), data, end),
            "Adam7" to input(header(interlace = 1), srgb(), data, end),
            "excessive dimensions" to input(header(width = 1_401), srgb(), data, end),
            "wrong first chunk" to input(srgb(), basic, data, end),
            "bad IHDR length" to input(Chunk("IHDR", ByteArray(12)), srgb(), data, end),
            "missing data" to input(basic, srgb(), end),
            "nonempty IEND" to input(basic, srgb(), data, Chunk("IEND", byteArrayOf(0)))
        )
        cases.forEach { (name, bytes) -> assertRejected(name, bytes) }
    }

    @Test fun pqReaderKeepsTheExactLinearRowAndAlphaWithOneBoundedXmpPacketAfterCicp() {
        val row = unfiltered(1, 1, 4, intArrayOf(1, 32_769, 65_535, 32_770))
        val cicp = Chunk("cICP", byteArrayOf(9, 16, 0, 1))
        val idat = Chunk("IDAT", compress(row))
        val plain = assemble(listOf(header(), cicp, idat, end))
        val reference = PrecisionPng16.Rec2020PqFrame.read(plain.inputStream()) {}
        val expected = FloatArray(4)
        reference.readLinearSrgbRow(0, expected) {}
        assertTrue(expected[3] > 0.49f && expected[3] < 0.51f)
        val framing = "XML:com.adobe.xmp".encodeToByteArray() + ByteArray(5)
        for (size in listOf(1, RegularCatalogXmp.MAX_BYTES.toInt())) {
            val packet = ByteArray(size) { 'x'.code.toByte() }
            val tagged = assemble(listOf(header(), cicp, Chunk("iTXt", framing + packet), idat, end))
            assertTrue(!plain.contentEquals(tagged))
            assertArrayEquals(packet, PrecisionPng16.readEmbeddedXmp(tagged.inputStream()))
            val frame = PrecisionPng16.Rec2020PqFrame.read(tagged.inputStream()) {}
            assertEquals(reference.info, frame.info)
            val actual = FloatArray(4)
            frame.readLinearSrgbRow(0, actual) {}
            assertArrayEquals(expected, actual, 0f)
            for (channel in 0..3) {
                assertEquals(expected[channel].toRawBits(), actual[channel].toRawBits())
            }
        }
    }

    @Test fun pqReaderRefusesMisplacedRepeatedMalformedOrCorruptXmpAndRequiresCicp() {
        val row = unfiltered(1, 1, 4, intArrayOf(1, 32_769, 65_535, 32_770))
        val data = compress(row)
        val cicp = Chunk("cICP", byteArrayOf(9, 16, 0, 1))
        val idat = Chunk("IDAT", data)
        val framing = "XML:com.adobe.xmp".encodeToByteArray() + ByteArray(5)
        val packet = "<xmp/>".encodeToByteArray()
        val xmp = Chunk("iTXt", framing + packet)
        fun png(vararg chunks: Chunk) = assemble(listOf(header(), *chunks, end))
        fun refuse(name: String, bytes: ByteArray) {
            assertThrows(name, IOException::class.java) {
                PrecisionPng16.Rec2020PqFrame.read(bytes.inputStream()) {}
            }
        }
        val valid = png(cicp, xmp, idat)
        val reference = PrecisionPng16.Rec2020PqFrame.read(valid.inputStream()) {}
        assertArrayEquals(packet, PrecisionPng16.readEmbeddedXmp(valid.inputStream()))
        val split = data.size / 2
        assertTrue(split in 1 until data.size)
        val first = Chunk("IDAT", data.copyOfRange(0, split))
        val last = Chunk("IDAT", data.copyOfRange(split, data.size))
        val contiguous = png(cicp, xmp, first, last)
        val divided = PrecisionPng16.Rec2020PqFrame.read(contiguous.inputStream()) {}
        val expected = FloatArray(4)
        val actual = FloatArray(4)
        reference.readLinearSrgbRow(0, expected) {}
        divided.readLinearSrgbRow(0, actual) {}
        assertArrayEquals(expected, actual, 0f)

        refuse("before cICP", png(xmp, cicp, idat))
        refuse("after IDAT", png(cicp, idat, xmp))
        refuse("between IDAT chunks", png(cicp, first, xmp, last))
        refuse("duplicate iTXt", png(cicp, xmp, xmp, idat))
        refuse("empty packet", png(cicp, Chunk("iTXt", framing), idat))
        val badHeader = framing.copyOf()
        badHeader[badHeader.lastIndex] = 1
        refuse("invalid iTXt framing", png(cicp, Chunk("iTXt", badHeader + packet), idat))
        val oversized = ByteArray(RegularCatalogXmp.MAX_BYTES.toInt() + 1) { 'x'.code.toByte() }
        refuse("oversized packet", png(cicp, Chunk("iTXt", framing + oversized), idat))
        refuse("no cICP", png(xmp, idat))

        // Skip the PNG signature, complete IHDR and cICP, then the iTXt length and type.
        val payloadAt = 8 + (12 + 13) + (12 + 4) + 8
        val crcAt = payloadAt + framing.size + packet.size
        assertArrayEquals(framing + packet, valid.copyOfRange(payloadAt, crcAt))
        val broken = valid.copyOf()
        broken[crcAt] = (broken[crcAt].toInt() xor 1).toByte()
        refuse("wrong iTXt CRC only", broken)
    }

    @Test fun acceptsOneBoundedStandardXmpPacketWithoutChangingPrecisionPixels() {
        val row = unfiltered(1, 1, 4, intArrayOf(1, 32_769, 65_535, 32_770))
        val data = compress(row)
        val pixels = Chunk("IDAT", data)
        val packet = "<rdf:Description>Crédit</rdf:Description>".encodeToByteArray()
        val framing = "XML:com.adobe.xmp".encodeToByteArray() + ByteArray(5)
        val xmp = Chunk("iTXt", framing + packet)
        val baseline = develop(fixture(header(), row)).second
        for (chunks in listOf(listOf(xmp, pixels), listOf(pixels, xmp))) {
            val source = assemble(listOf(header(), srgb()) + chunks + end)
            assertArrayEquals(packet, PrecisionPng16.readEmbeddedXmp(source.inputStream()))
            assertArrayEquals(baseline, develop(source).second)
        }
        val halfway = data.size / 2
        val invalid = mapOf(
            "duplicate XMP" to listOf(xmp, pixels, xmp),
            "unsupported XML compression" to listOf(
                Chunk("iTXt", (framing + packet).apply { this[framing.size - 4] = 1 }), pixels),
            "oversized XMP" to listOf(Chunk("iTXt", framing + ByteArray(RegularCatalogXmp.MAX_BYTES + 1)), pixels),
            "separated image data" to listOf(Chunk("IDAT", data.copyOfRange(0, halfway)), xmp,
                Chunk("IDAT", data.copyOfRange(halfway, data.size)))
        )
        invalid.forEach { (name, chunks) ->
            assertRejected(name, assemble(listOf(header(), srgb()) + chunks + end))
        }
    }

    @Test fun acceptsBoundedBareTiffExifBeforePixelsAndRejectsInvalidFraming() {
        val row = unfiltered(1, 1, 4, intArrayOf(1, 32_769, 65_535, 32_770))
        val pixels = Chunk("IDAT", compress(row))
        val packet = hex("49 49 2a 00 08 00 00 00 00 00 00 00 00 00")
        val exif = Chunk("eXIf", packet)
        fun png(vararg chunks: Chunk) = assemble(listOf(header(), srgb()) + chunks + end)
        val original = png(exif, pixels)
        assertArrayEquals(packet, PrecisionPng16.readEmbeddedExif(original.inputStream()))
        assertArrayEquals(develop(fixture(header(), row)).second, develop(original).second)
        assertEquals(null, PrecisionPng16.readEmbeddedExif(png(pixels).inputStream()))

        val wrongCrc = original.copyOf().apply {
            val crcAt = 8 + 25 + 13 + 8 + packet.size
            this[crcAt] = (this[crcAt].toInt() xor 1).toByte()
        }
        val invalid = mapOf(
            "duplicate EXIF" to png(exif, exif, pixels),
            "EXIF after image data" to png(pixels, exif),
            "JPEG prefix" to png(Chunk("eXIf", "Exif\u0000\u0000".encodeToByteArray() + packet), pixels),
            "oversized EXIF" to png(Chunk("eXIf", packet.copyOf(65_528)), pixels),
            "invalid EXIF CRC" to wrongCrc
        )
        invalid.forEach { (name, bytes) ->
            assertRejected(name, bytes)
            assertThrows(IOException::class.java) { PrecisionPng16.readEmbeddedExif(bytes.inputStream()) }
        }
    }

    @Test fun rejectsTruncationCrcMalformedFilterAndExtraZlibData() {
        val row = unfiltered(1, 1, 4, intArrayOf(1, 2, 3, 65_535))
        val compressed = compress(row)
        val valid = fixture(header(), row)
        val corruptIdatCrc = valid.copyOf().also { bytes ->
            // IEND occupies the final 12 bytes. The preceding byte belongs to the IDAT CRC.
            bytes[bytes.size - 13] = (bytes[bytes.size - 13].toInt() xor 1).toByte()
        }
        fun withData(bytes: ByteArray, width: Int = 1): ByteArray = assemble(listOf(
            header(width = width), srgb(), Chunk("IDAT", bytes), end
        ))
        val overBudgetChunk = assemble(listOf(header(), srgb())) +
            ints(PrecisionPng16.MAX_SOURCE_BYTES) + "IDAT".toByteArray(Charsets.US_ASCII)
        val tooManyChunks = assemble(listOf(header(), srgb()) +
            List(4_096) { Chunk("IDAT", ByteArray(0)) } + end)
        val cases = mapOf(
            "truncated chunk" to valid.copyOf(valid.size - 1),
            "CRC mismatch" to corruptIdatCrc,
            "invalid filter" to withData(compress(row.copyOf().also { it[0] = 5 })),
            "too many decompressed rows" to withData(compress(row + row)),
            "too few decompressed samples" to withData(compressed, width = 2),
            "missing zlib trailer" to withData(compressed.copyOf(compressed.size - 2)),
            "trailing zlib bytes" to withData(compressed + byteArrayOf(123)),
            "trailing PNG bytes" to (valid + byteArrayOf(0)),
            "chunk exceeds byte cap" to overBudgetChunk,
            "excessive chunk count" to tooManyChunks
        )
        cases.forEach { (name, bytes) -> assertRejected(name, bytes) }
    }

    @Test fun untaggedPickerUsesTheFullNativeRasterAndMetadataValidation() {
        val basic = header(colorType = 2)
        val row = unfiltered(1, 1, 3, intArrayOf(32_769, 125, 65_535))
        val data = Chunk("IDAT", compress(row))
        val valid = assemble(listOf(basic, data, end))
        val probe = RegularPrecisionSource.openForPicker(valid.inputStream())
            as RegularPrecisionSource.OpenResult.AssignmentRequired
        for (choice in RegularWorkingProfile.entries) {
            val source = RegularPrecisionSource.openManaged(valid.inputStream(), probe.assign(choice)) {}
            assertEquals(PrecisionPng16.Info(1, 1, false, 0, choice.space), source.frame.info)
        }

        val p3Profile = PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3)
        val tagged = assemble(listOf(basic, icc(p3Profile), data, end))
        val managed = RegularPrecisionSource.openManaged(tagged.inputStream(), null) {}
        val picked = RegularPrecisionSource.openForPicker(tagged.inputStream())
            as RegularPrecisionSource.OpenResult.Opened
        assertEquals(managed.identity, picked.source.identity)
        val pickedPng = picked.source as RegularPrecisionSource
        assertEquals(managed.frame.info, pickedPng.frame.info)

        fun candidate(vararg chunks: Chunk): ByteArray = assemble(listOf(basic) + chunks + end)
        val invalid = mapOf(
            "gamma hint" to candidate(Chunk("gAMA", ints(45_455)), data),
            "chromaticity hint" to candidate(Chunk("cHRM",
                ints(31_270, 32_900, 64_000, 33_000, 30_000, 60_000, 15_000, 6_000)), data),
            "HDR signal" to candidate(Chunk("cICP", byteArrayOf(9, 16, 0, 1)), data),
            "unsupported SDR signal" to candidate(Chunk("cICP", byteArrayOf(1, 13, 0, 1)), data),
            "unknown ICC" to candidate(icc(ByteArray(132)), data),
            "malformed sRGB" to candidate(srgb(4), data),
            "conflicting declarations" to candidate(srgb(), icc(p3Profile), data),
            "late declaration" to candidate(data, srgb()),
            "color-key transparency" to candidate(Chunk("tRNS", ByteArray(6)), data),
            "grayscale" to assemble(listOf(header(colorType = 0), data, end)),
            "8-bit" to assemble(listOf(header(colorType = 2, depth = 8), data, end)),
            "Adam7" to assemble(listOf(header(colorType = 2, interlace = 1), data, end)),
            "excessive dimensions" to assemble(listOf(header(colorType = 2, width = PrecisionPng16.MAX_EDGE + 1), data, end)),
            "invalid filter" to candidate(Chunk("IDAT", compress(row.copyOf().apply { this[0] = 5 }))),
            "extra scanline" to candidate(Chunk("IDAT", compress(row + row))),
            "truncated zlib" to candidate(Chunk("IDAT", data.data.copyOf(data.data.size - 2))),
            "trailing zlib bytes" to candidate(Chunk("IDAT", data.data + byteArrayOf(1))),
            "bad IDAT CRC" to valid.copyOf().apply { this[size - 13] = (this[size - 13].toInt() xor 1).toByte() },
            "truncated IEND" to valid.copyOf(valid.size - 1),
            "trailing PNG bytes" to (valid + byteArrayOf(0)),
            "over-budget chunk" to assemble(listOf(basic)) +
                ints(PrecisionPng16.MAX_SOURCE_BYTES) + "IDAT".toByteArray(Charsets.US_ASCII),
            "too many chunks" to assemble(listOf(basic) + List(4_096) { Chunk("IDAT", ByteArray(0)) } + end)
        )
        for ((name, bytes) in invalid) {
            assertThrows(name, IOException::class.java) { RegularPrecisionSource.openForPicker(bytes.inputStream()) }
        }
    }

    @Test fun managedSrgbGrayscaleUsesEncodedFilterStrideAndPreservesNativeSamples() {
        data class Layout(val colorType: Int, val scanlines: ByteArray, val expected: IntArray)
        // Hand-encoded Sub and Paeth rows. Gray uses two bytes per pixel; gray + alpha uses four.
        val layouts = listOf(
            Layout(0, hex("""
                01 80 00 00 01 4a fd
                04 91 22 22 00 c4 57
            """), intArrayOf(
                0x8000, 0x8000, 0x8000, 0x8001, 0x8001, 0x8001, 0xcafe, 0xcafe, 0xcafe,
                0x1122, 0x1122, 0x1122, 0x3322, 0x3322, 0x3322, 0x4455, 0x4455, 0x4455
            )),
            Layout(4, hex("""
                01 80 00 30 39 00 01 00 01 4a fd ba 27
                04 91 22 d0 c7 22 00 80 01 c4 57 15 c5
            """), intArrayOf(
                0x8000, 0x8000, 0x8000, 0x3039, 0x8001, 0x8001, 0x8001, 0x303a, 0xcafe, 0xcafe, 0xcafe, 0xea61,
                0x1122, 0x1122, 0x1122, 0, 0x3322, 0x3322, 0x3322, 0x8001, 0x4455, 0x4455, 0x4455, 0xffff
            ))
        )
        for (layout in layouts) {
            val compressed = compress(layout.scanlines)
            val head = header(width = 3, height = 2, colorType = layout.colorType)
            val data = listOf(Chunk("IDAT", compressed.copyOfRange(0, 3)),
                Chunk("IDAT", compressed.copyOfRange(3, compressed.size)), end)
            fun input(vararg metadata: Chunk) = assemble(listOf(head) + metadata.toList() + data)
            val tagged = input(srgb(2))
            val picked = RegularPrecisionSource.openForPicker(tagged.inputStream())
                as RegularPrecisionSource.OpenResult.Opened
            val reopened = RegularPrecisionSource.openManaged(tagged.inputStream(), picked.source.identity) {}
            val catalogImport = RegularPrecisionSource.openCatalog(tagged.inputStream())
            val catalogReopened = RegularPrecisionSource.openCatalog(tagged.inputStream(), catalogImport.identity)
            val hasAlpha = layout.colorType == 4
            val expectedInfo = PrecisionPng16.Info(3, 2, hasAlpha, 2)
            assertEquals(expectedInfo, (picked.source as RegularPrecisionSource).frame.info)
            for (source in listOf(reopened, catalogImport, catalogReopened)) {
                assertEquals(picked.source.identity, source.identity)
                assertEquals(expectedInfo, source.frame.info)
                val destination = ByteArrayOutputStream()
                source.frame.writePng(destination, exposureEv = 0f)
                val decoded = readOutput(destination.toByteArray())
                assertEquals(16, decoded.depth)
                assertEquals(if (hasAlpha) 6 else 2, decoded.colorType)
                assertEquals(2, decoded.intent)
                assertArrayEquals(layout.expected, decoded.samples)
            }

            assertThrows(IOException::class.java) { PrecisionPng16.read(tagged.inputStream()) }
            assertThrows(IOException::class.java) {
                PrecisionPng16.Frame.readAssigned(tagged.inputStream(), PrecisionTiff16.ColorSpace.SRGB) {}
            }
            assertThrows(IOException::class.java) { PrecisionPng16.Rec2020PqFrame.read(tagged.inputStream()) {} }
            val p3 = icc(PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3))
            val unsupported = listOf(
                input(),
                input(p3),
                input(srgb(2), Chunk("tRNS", byteArrayOf(0, 0))),
                assemble(listOf(header(width = 3, height = 2, colorType = layout.colorType, interlace = 1),
                    srgb(2)) + data)
            )
            for (bytes in unsupported) {
                assertThrows(IOException::class.java) { RegularPrecisionSource.openForPicker(bytes.inputStream()) }
                assertThrows(IOException::class.java) { RegularPrecisionSource.openCatalog(bytes.inputStream()) }
            }
        }
    }

    @Test fun cancellationBeforeEncodeDoesNotWriteToDestination() {
        val valid = fixture(header(), unfiltered(1, 1, 4, intArrayOf(1, 2, 3, 4)))
        var endRead = false
        val source = object : java.io.ByteArrayInputStream(valid) {
            override fun read(): Int = super.read().also { if (it == -1) endRead = true }
        }
        val destination = ByteArrayOutputStream()
        val cancel = CancellationException("Superseded precision request")
        val thrown = assertThrows(CancellationException::class.java) {
            PrecisionPng16.develop(source, destination, exposureEv = 0f) {
                if (endRead) throw cancel
            }
        }
        assertSame(cancel, thrown)
        assertEquals(0, destination.size())
    }

    @Test fun immutableFrameCanProduceAnExplicitProxyAndRepeatExactExports() {
        val samples = intArrayOf(
            32_768, 0, 65_535, 0,
            32_769, 1, 2_047, 32_769,
            32_770, 2_048, 65_535, 65_535
        )
        val source = fixture(header(width = 3, height = 1), unfiltered(3, 1, 4, samples), intent = 2)
        val frame = PrecisionPng16.read(source.inputStream())
        assertEquals(PrecisionPng16.Info(3, 1, true, 2), frame.info)
        val proxy = frame.displayProxy(maxEdge = 2, exposureEv = 1f)
        assertEquals(2, proxy.width)
        assertEquals(1, proxy.height)
        assertArrayEquals(intArrayOf(0x00af00ff, 0xffaf0fff.toInt()), proxy.straightArgb)
        proxy.straightArgb[0] = -1

        val adjusted = ByteArrayOutputStream()
        assertEquals(frame.info, frame.writePng(adjusted, exposureEv = 1f))
        assertArrayEquals(intArrayOf(
            44_947, 0, 65_535, 0,
            44_948, 2, 3_893, 32_769,
            44_950, 3_894, 65_535, 65_535
        ), readOutput(adjusted.toByteArray()).samples)
        val neutral = ByteArrayOutputStream()
        frame.writePng(neutral, exposureEv = 0f)
        assertArrayEquals(samples, readOutput(neutral.toByteArray()).samples)
        assertArrayEquals(intArrayOf(0x00af00ff, 0xffaf0fff.toInt()),
            frame.displayProxy(maxEdge = 2, exposureEv = 1f).straightArgb)
    }

    @Test fun frameChecksCancellationAndExposureBeforeBeginningOutput() {
        val source = fixture(header(), unfiltered(1, 1, 4, intArrayOf(1, 2, 3, 4)))
        val frame = PrecisionPng16.read(source.inputStream())
        val destination = ByteArrayOutputStream()
        val cancel = CancellationException("Superseded decoded frame")
        val thrown = assertThrows(CancellationException::class.java) {
            frame.writePng(destination, exposureEv = 1f) { throw cancel }
        }
        assertSame(cancel, thrown)
        assertThrows(IllegalArgumentException::class.java) {
            frame.writePng(destination, exposureEv = Float.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            frame.displayProxy(PrecisionPng16.MAX_EDGE + 1, exposureEv = 0f)
        }
        assertEquals(0, destination.size())
    }

    @Test fun linearSourceEncodesDistinctUint16ValuesAndClipsOnlyAtSrgbOutput() {
        val samples = floatArrayOf(0f, .18f, .18002f, .5f, 1.4f, -.2f)
        val destination = ByteArrayOutputStream()
        val info = PrecisionPng16.writeLinearSrgb(2, 1, destination) { row, expected ->
            assertEquals(0, row)
            samples.copyInto(expected)
        }
        assertEquals(PrecisionPng16.Info(2, 1, false, 0), info)
        val decoded = readOutput(destination.toByteArray())
        assertArrayEquals(intArrayOf(0, 30235, 30237, 48192, 65535, 0), decoded.samples)
        assertArrayEquals(floatArrayOf(0f, .18f, .18002f, .5f, 1.4f, -.2f), samples, 0f)
    }

    @Test fun linearSourceChecksGeometryAndMissingRowsAndKeepsStreamsBorrowed() {
        val destination = ByteArrayOutputStream()
        assertThrows(IllegalArgumentException::class.java) {
            PrecisionPng16.writeLinearSrgb(1401, 1, destination) { _, _ -> error("Unexpected row") }
        }
        assertEquals(0, destination.size())
        assertThrows(IllegalArgumentException::class.java) {
            PrecisionPng16.writeLinearSrgb(1, 2, destination) { index, samples ->
                if (index == 0) samples.fill(0f) else samples[0] = .5f
            }
        }
    }

    private data class Chunk(val type: String, val data: ByteArray)

    private data class Output(
        val width: Int, val height: Int, val depth: Int, val colorType: Int,
        val intent: Int, val idatCount: Int, val samples: IntArray
    )

    private val signature = hex("89 50 4e 47 0d 0a 1a 0a")
    private val end = Chunk("IEND", byteArrayOf())

    private fun header(
        width: Int = 1, height: Int = 1, depth: Int = 16, colorType: Int = 6, interlace: Int = 0
    ) = Chunk("IHDR", ints(width, height) + byteArrayOf(depth.toByte(), colorType.toByte(), 0, 0,
        interlace.toByte()))

    private fun srgb(intent: Int = 0) = Chunk("sRGB", byteArrayOf(intent.toByte()))

    private fun icc(profile: ByteArray) =
        Chunk("iCCP", "Fixture".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 0) + compress(profile))

    private fun fixture(header: Chunk, scanlines: ByteArray, intent: Int = 0): ByteArray = assemble(
        listOf(header, srgb(intent), Chunk("IDAT", compress(scanlines)), end)
    )

    private fun assemble(chunks: List<Chunk>): ByteArray {
        val sink = ByteArrayOutputStream()
        DataOutputStream(sink).use { writer ->
            writer.write(signature)
            for (chunk in chunks) {
                val type = chunk.type.toByteArray(Charsets.US_ASCII)
                writer.writeInt(chunk.data.size)
                writer.write(type)
                writer.write(chunk.data)
                writer.writeInt(CRC32().apply { update(type); update(chunk.data) }.value.toInt())
            }
        }
        return sink.toByteArray()
    }

    private fun unfiltered(width: Int, height: Int, channels: Int, samples: IntArray): ByteArray {
        val bytes = ByteBuffer.allocate(height * (1 + width * channels * 2))
        var offset = 0
        repeat(height) {
            bytes.put(0)
            repeat(width * channels) { bytes.putShort(samples[offset++].toShort()) }
        }
        assertEquals(samples.size, offset)
        return bytes.array()
    }

    private fun compress(scanlines: ByteArray): ByteArray {
        val sink = ByteArrayOutputStream()
        DeflaterOutputStream(sink).use { it.write(scanlines) }
        return sink.toByteArray()
    }

    private fun develop(input: ByteArray, ev: Float = 0f): Pair<PrecisionPng16.Info, ByteArray> {
        val destination = ByteArrayOutputStream()
        val info = PrecisionPng16.develop(input.inputStream(), destination, ev)
        return info to destination.toByteArray()
    }

    private fun assertRejected(name: String, input: ByteArray) {
        val output = ByteArrayOutputStream()
        assertThrows(name, IOException::class.java) { PrecisionPng16.develop(input.inputStream(), output, 1f) }
        assertEquals("Rejected source started output for $name", 0, output.size())
    }

    /** Minimal independent reader for the writer's specified unfiltered output. */
    private fun readOutput(bytes: ByteArray): Output {
        val input = DataInputStream(bytes.inputStream())
        assertArrayEquals(signature, input.readNBytes(8))
        val compressed = ByteArrayOutputStream()
        var width = 0
        var height = 0
        var depth = 0
        var colorType = 0
        var intent = -1
        var idatCount = 0
        val chunks = mutableListOf<String>()
        while (true) {
            val length = input.readInt()
            val typeBytes = input.readNBytes(4)
            val name = String(typeBytes, Charsets.US_ASCII)
            val body = input.readNBytes(length)
            assertEquals(length, body.size)
            val crc = CRC32().apply { update(typeBytes); update(body) }.value.toInt()
            assertEquals("Valid $name CRC", crc, input.readInt())
            chunks += name
            when (name) {
                "IHDR" -> DataInputStream(body.inputStream()).use {
                    width = it.readInt()
                    height = it.readInt()
                    depth = it.readUnsignedByte()
                    colorType = it.readUnsignedByte()
                    assertArrayEquals(byteArrayOf(0, 0, 0), it.readNBytes(3))
                    assertEquals(-1, it.read())
                }
                "sRGB" -> intent = body.single().toInt()
                "gAMA" -> assertEquals(45_455, DataInputStream(body.inputStream()).readInt())
                "IDAT" -> {
                    compressed.write(body)
                    idatCount++
                }
                "IEND" -> {
                    assertEquals(0, body.size)
                    break
                }
                else -> error("Unexpected output chunk: $name")
            }
        }
        assertEquals(listOf("IHDR", "sRGB", "gAMA") + List(idatCount) { "IDAT" } + "IEND", chunks)
        assertEquals(-1, input.read())
        val channels = if (colorType == 6) 4 else 3
        val samples = IntArray(width * height * channels)
        DataInputStream(InflaterInputStream(compressed.toByteArray().inputStream())).use { raw ->
            var offset = 0
            repeat(height) {
                assertEquals(0, raw.readUnsignedByte())
                repeat(width * channels) { samples[offset++] = raw.readUnsignedShort() }
            }
            assertEquals(-1, raw.read())
        }
        return Output(width, height, depth, colorType, intent, idatCount, samples)
    }

    private fun ints(vararg values: Int): ByteArray = ByteBuffer.allocate(values.size * 4).let { buffer ->
        values.forEach { buffer.putInt(it) }
        buffer.array()
    }

    private fun hex(value: String): ByteArray = value.trim().split(Regex("\\s+"))
        .map { it.toInt(16).toByte() }.toByteArray()
}
