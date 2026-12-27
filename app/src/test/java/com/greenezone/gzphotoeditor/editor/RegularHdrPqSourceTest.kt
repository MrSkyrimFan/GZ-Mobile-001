package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.CRC32
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RegularHdrPqSourceTest {
    @get:Rule val scratch = TemporaryFolder()

    @Test fun straightenedPqExportReopensWithExactStraightCoverage() {
        val format = RegularPrecisionFormat.REC2020_PQ_PNG16
        val source = RegularDevelopSource.open(fixture(PQ).inputStream(), format, null) {} as RegularHdrLinearSource
        val edit = EditDocument(precisionPerspective = RegularPerspectiveEdits(straighten = 15f))
        val exported = ByteArrayOutputStream().also { source.writeHdrPqPng(it, edit, scratch.root) }.toByteArray()
        assertEquals(6, exported[25].toInt()) // IHDR color type RGBA.
        val reopened = RegularDevelopSource.open(exported.inputStream(), format, null) {}
        assertEquals(4, reopened.identity.width)
        assertEquals(2, reopened.identity.height)
        assertEquals(exported.size.toLong(), reopened.identity.byteLength)

        val rows = reopened.linearRows(PrecisionTiff16.ColorSpace.SRGB) {}
        assertTrue(rows.hasAlpha)
        val row = FloatArray(16)
        rows.read(0, row)
        // Inverse rotation about (1.5, 0.5) moves (0, 0) to x=-.078298
        // and (3, 0) to y=-.371191. The in-bounds bilinear weights are .921702
        // and .628809, which quantize directly as straight UNORM16 coverage.
        assertEquals(60_404 / 65_535f, row[3], 0f)
        assertEquals(1f, row[7], 0f)
        assertEquals(41_209 / 65_535f, row[15], 0f)
        // The top-right sample is a mix of the Rec.2020 red and neutral highlight.
        // Its RGB levels retain full straight color at partial coverage.
        assertArrayEquals(floatArrayOf(4.33662f, 4.01442f, 4.03363f), row.copyOfRange(12, 15), .001f)
        val display = reopened.displayProxy(4, 0f)
        assertEquals(235, display.straightArgb[0] ushr 24)
        assertEquals(160, display.straightArgb[3] ushr 24)
    }

    @Test fun fullRangePqDecodesAbsoluteLightAndSignedD65WorkingRgbFromExactBytes() {
        val bytes = fixture(PQ)
        val format = RegularPrecisionFormat.REC2020_PQ_PNG16
        val source = RegularDevelopSource.open(bytes.inputStream(), format, null) {}
        assertEquals(format, source.format)
        assertEquals(4, source.identity.width)
        assertEquals(2, source.identity.height)
        assertEquals(bytes.size.toLong(), source.identity.byteLength)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(digest, source.identity.sha256)
        val rows = source.linearRows(PrecisionTiff16.ColorSpace.SRGB) {}
        val rgb = FloatArray(12)
        rows.read(1, rgb)

        // Independently calculated BT.2100 luminances at 0/32768/38055/49271:
        // 0, 92.25276, 202.98679 and 1000.00157 nits. The Rec.2020 red column
        // uses independent D65 XYZ primaries matrices and retains negative working channels.
        assertArrayEquals(floatArrayOf(
            0f, 0f, 0f,
            .45444710f, .45444710f, .45444710f,
            1.66038293f, -.12454238f, -.01814958f,
            4.92611613f, 4.92611613f, 4.92611613f
        ), rgb, .00002f)
        val display = source.displayProxy(4, 0f)
        assertEquals(0xffb4b4b4.toInt(), display.straightArgb[1])
        assertEquals(0xffffffff.toInt(), display.straightArgb[3])
        val reopened = RegularDevelopSource.open(bytes.inputStream(), format, source.identity) {}
        assertEquals(source.identity, reopened.identity)
        val otherIdentity = source.identity.copy(sha256 = "0".repeat(64))
        assertThrows(RegularPrecisionSource.SourceChanged::class.java) {
            RegularDevelopSource.open(bytes.inputStream(), format, otherIdentity) {}
        }
    }

    @Test fun onlyExplicitRgb16PqRouteAcceptsTheSupportedColorEncoding() {
        val bytes = fixture(PQ)
        assertThrows(PrecisionPng16.UnsupportedOpenColorSignal::class.java) {
            PrecisionPng16.requireOrdinarySdrColor(bytes.inputStream()) {}
        }
        assertThrows(PrecisionPng16.UnsupportedOpenColorSignal::class.java) {
            RegularDevelopSource.open(bytes.inputStream(), RegularPrecisionFormat.PNG16, null) {}
        }
        for (unsupported in listOf(HLG, NARROW_RANGE)) {
            val error = assertThrows(IOException::class.java) {
                RegularDevelopSource.open(
                    fixture(unsupported).inputStream(), RegularPrecisionFormat.REC2020_PQ_PNG16, null
                ) {}
            }
            assertTrue(error.message.orEmpty().contains("full-range Rec.2020 PQ"))
        }
    }

    @Test fun optionalPqMetadataIsSourceOwnedAndRequiresValidPngFraming() {
        val bare = fixture(PQ)
        val header = bare.copyOfRange(0, 33)
        val color = bare.copyOfRange(33, 49)
        val data = bare.copyOfRange(49, bare.size - 12)
        val end = bare.takeLast(12).toByteArray()
        val mastering = ByteBuffer.allocate(24).apply {
            for (xy in intArrayOf(34_000, 16_000, 13_250, 34_500, 7_500, 3_000, 15_635, 16_450)) {
                putShort(xy.toShort())
            }
            putInt(10_000_000)
            putInt(50)
        }.array()
        // A zero MaxFALL is allowed when the average is unknown.
        val light = ByteBuffer.allocate(8).putInt(2_500_000).putInt(0).array()
        val mdcv = chunk("mDCV", mastering)
        val clli = chunk("cLLI", light)
        val tagged = header + mdcv + color + clli + data + end
        val format = RegularPrecisionFormat.REC2020_PQ_PNG16
        fun open(bytes: ByteArray, expected: RegularPrecisionSource.Identity? = null) =
            RegularDevelopSource.open(bytes.inputStream(), format, expected) {}
        val plain = open(bare)
        val reference = FloatArray(12)
        plain.linearRows(PrecisionTiff16.ColorSpace.SRGB) {}.read(1, reference)
        for (withMetadata in listOf(tagged, header + color + mdcv + data + end, header + clli + color + data + end)) {
            val source = open(withMetadata)
            val row = FloatArray(12)
            source.linearRows(PrecisionTiff16.ColorSpace.SRGB) {}.read(1, row)
            assertArrayEquals(reference, row, 0f)
            assertEquals(withMetadata.size.toLong(), source.identity.byteLength)
            assertEquals(source.identity, open(withMetadata, source.identity).identity)
            assertThrows(RegularPrecisionSource.SourceChanged::class.java) { open(bare, source.identity) }
        }
        assertThrows(PrecisionPng16.UnsupportedOpenColorSignal::class.java) {
            PrecisionPng16.requireOrdinarySdrColor(tagged.inputStream()) {}
        }

        fun assertRefused(bytes: ByteArray, message: String) {
            val error = assertThrows(IOException::class.java) { open(bytes) }
            assertTrue(error.message.orEmpty(), error.message.orEmpty().contains(message))
        }
        assertRefused(header + mdcv + clli + data + end, "explicit full-range Rec.2020 PQ")
        for ((name, payload) in listOf("mDCV" to mastering, "cLLI" to light)) {
            val valid = chunk(name, payload)
            val misplaced = "Duplicate or misplaced $name chunk."
            assertRefused(header + color + valid + valid + data + end, misplaced)
            assertRefused(header + color + data + valid + end, misplaced)
            assertRefused(header + color + chunk(name, payload.copyOf(payload.size - 1)) + data + end,
                "Invalid length for PNG $name.")
            val corrupt = valid.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
            assertRefused(header + color + corrupt + data + end, "PNG $name CRC mismatch.")
            val oversized = payload.copyOf().also { ByteBuffer.wrap(it).putInt(it.size - 4, Int.MIN_VALUE) }
            assertRefused(header + color + chunk(name, oversized) + data + end, "Invalid luminance value in PNG $name.")
        }
    }

    @Test fun pqWriterCreditReopensWithExactIdentityButRejectsDifferentCreditAtTheSameLength() {
        val width = 4
        val height = 2
        val pixels = arrayOf(
            intArrayOf(
                0x83f8, 0x495d, 0x35d2, 0x5a4d,
                0x94a7, 0x94a7, 0x94a7, 0x0000,
                0x495d, 0x35d2, 0x83f8, 0xffff,
                0x35d2, 0x83f8, 0x495d, 0x8000
            ),
            intArrayOf(
                0x35d2, 0x83f8, 0x495d, 0x4000,
                0x495d, 0x35d2, 0x83f8, 0x8000,
                0x83f8, 0x495d, 0x35d2, 0xffff,
                0x94a7, 0x94a7, 0x94a7, 0x0000
            )
        )
        fun emit(packet: ByteArray?): ByteArray = ByteArrayOutputStream().also { output ->
            PrecisionPng16.writeRec2020Pq(width, height, output, hasAlpha = true,
                cancelCheck = {}, xmpPacket = packet) { y, row ->
                pixels[y].forEachIndexed { index, code -> row[index] = code.toShort() }
            }
        }.toByteArray()
        fun identity(bytes: ByteArray): RegularPrecisionSource.Identity {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
            return RegularPrecisionSource.Identity(digest, bytes.size.toLong(), width, height)
        }
        fun reopen(bytes: ByteArray, expected: RegularPrecisionSource.Identity): Array<FloatArray> =
            bytes.inputStream().use { input ->
                val opened = RegularHdrPqSource.open(input, expected) {}
                val rows = opened.linearRows(PrecisionTiff16.ColorSpace.SRGB) {}
                assertTrue(rows.hasAlpha)
                Array(height) { y -> FloatArray(width * 4).also { rows.read(y, it) } }
            }

        val uncredited = emit(null)
        val plainWire = assertPqCreditChunkPlacement(uncredited, credited = false)
        val plainRows = reopen(uncredited, identity(uncredited))

        val packetA = requireNotNull(RegularCatalogXmp.writeJpegRights(
            RegularJpegRights(creditLine = "PQ credit A", copyrightNotice = null)
        ))
        val packetB = requireNotNull(RegularCatalogXmp.writeJpegRights(
            RegularJpegRights(creditLine = "PQ credit B", copyrightNotice = null)
        ))
        assertEquals(packetA.size, packetB.size)
        assertTrue(!packetA.contentEquals(packetB))
        val creditedA = emit(packetA)
        val creditedB = emit(packetB)
        val wireA = assertPqCreditChunkPlacement(creditedA, credited = true)
        val wireB = assertPqCreditChunkPlacement(creditedB, credited = true)
        assertEquals(plainWire.size, wireA.size)
        assertEquals(plainWire.size, wireB.size)
        for (index in plainWire.indices) {
            assertArrayEquals(plainWire[index], wireA[index])
            assertArrayEquals(plainWire[index], wireB[index])
        }
        assertEquals(creditedA.size, creditedB.size)
        assertTrue(!creditedA.contentEquals(creditedB))
        val identityA = identity(creditedA)
        val identityB = identity(creditedB)
        assertTrue(identityA != identityB)

        // Both deliveries must first be independently readable with their own identities.
        val rowsA = reopen(creditedA, identityA)
        val rowsB = reopen(creditedB, identityB)
        for (y in 0 until height) {
            assertArrayEquals(plainRows[y], rowsA[y], 0f)
            assertArrayEquals(plainRows[y], rowsB[y], 0f)
        }
        assertThrows(RegularPrecisionSource.SourceChanged::class.java) {
            reopen(creditedB, identityA)
        }
    }

    /** Inspect the writer's emitted layout only. The production opener decodes the samples. */
    private fun assertPqCreditChunkPlacement(bytes: ByteArray, credited: Boolean): List<ByteArray> {
        val input = ByteBuffer.wrap(bytes)
        val signature = ByteArray(8).also { input.get(it) }
        assertArrayEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a), signature)
        val types = mutableListOf<String>()
        val withoutCredit = mutableListOf<ByteArray>()
        while (input.hasRemaining()) {
            val start = input.position()
            check(input.remaining() >= 12)
            val length = input.int
            check(length in 0..(input.remaining() - 8))
            val type = ByteArray(4).also { input.get(it) }.toString(Charsets.US_ASCII)
            types += type
            if (type == "IHDR") {
                assertEquals(13, length)
                val header = input.position()
                assertEquals(4, input.getInt(header))
                assertEquals(2, input.getInt(header + 4))
                assertEquals(16, input.get(header + 8).toInt())
                assertEquals(6, input.get(header + 9).toInt())
            }
            input.position(input.position() + length + 4)
            if (type != "iTXt") withoutCredit += bytes.copyOfRange(start, input.position())
        }
        assertEquals("IHDR", types.first())
        assertEquals("IEND", types.last())
        val firstData = types.indexOf("IDAT")
        assertTrue(firstData > 0)
        assertEquals(if (credited) 1 else 0, types.count { it == "iTXt" })
        if (credited) assertTrue(types.indexOf("iTXt") in 1 until firstData)
        return withoutCredit
    }

    private fun chunk(name: String, payload: ByteArray): ByteArray {
        val type = name.toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply {
            update(type)
            update(payload)
        }
        return ByteBuffer.allocate(12 + payload.size).putInt(payload.size).put(type)
            .put(payload).putInt(crc.value.toInt()).array()
    }

    private fun fixture(base64: String): ByteArray = Base64.getDecoder().decode(base64)

    private companion object {
        const val PQ =
            "iVBORw0KGgoAAAANSUhEUgAAAAQAAAACEAIAAACgWjZ3AAAABGNJQ1AJEAABTSMj/gAAABhJREFUeJxjYACDBjCcshzEPlAOggy4JAAGOQzBkxUioAAAAABJRU5ErkJggg=="
        const val HLG =
            "iVBORw0KGgoAAAANSUhEUgAAAAQAAAACEAIAAACgWjZ3AAAABGNJQ1AJEgABTqf3kAAAABhJREFUeJxjYACDBjCcshzEPlAOggy4JAAGOQzBkxUioAAAAABJRU5ErkJggg=="
        const val NARROW_RANGE =
            "iVBORw0KGgoAAAANSUhEUgAAAAQAAAACEAIAAACgWjZ3AAAABGNJQ1AJEAAAOiQTaAAAABhJREFUeJxjYACDBjCcshzEPlAOggy4JAAGOQzBkxUioAAAAABJRU5ErkJggg=="
    }
}
