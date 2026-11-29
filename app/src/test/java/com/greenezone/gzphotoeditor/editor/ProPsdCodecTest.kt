package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

class ProPsdCodecTest {
    private val topId = 702
    private val lowerId = 151
    private val uuid = "cafe0000-0000-4000-8000-000000004911"
    private val upper = intArrayOf(0x00112233, 0x8088aacc.toInt(), 0xff010203.toInt(),
        0xffbb0088.toInt(), 0x01bb00ee, 0x11bb00aa)
    private val lower = intArrayOf(0xff110022.toInt(), 0xff007799.toInt())
    private val merged = intArrayOf(0x009a3355, 0x80213fff.toInt(), 0xffeef0f7.toInt(),
        0xff090909.toInt(), 0x10eec1b2, 0x00c00102)

    @Test
    fun adobeLayoutWithPackBitsAndPermutedChannelsPreservesStraightAlphaAndLayerRecords() {
        val result = read(external())
        assertEquals(ProPixelSize(3, 2), result.size)
        assertEquals(listOf(lowerId, topId), result.layers.map { it.id })
        assertEquals(listOf(topId), result.selectedIds)
        val top = result.layers.last()
        val bottom = result.layers.first()
        assertEquals("Top 🖌", top.name)
        assertEquals("Lower", bottom.name)
        assertEquals(-1, top.x)
        assertEquals(3, top.y)
        assertEquals(2, bottom.x)
        assertEquals(-2, bottom.y)
        assertEquals(179, top.opacity)
        assertEquals(ProBlend.MULTIPLY, top.blend)
        assertEquals(ProBlend.EXCLUSION, bottom.blend)
        assertFalse(top.visible)
        assertTrue(bottom.visible)
        assertEquals(7, top.protection)
        assertEquals(uuid, top.nativeId)
        assertFalse(bottom.pixels.hasAlpha)
        assertArrayEquals(upper, unpack(top.pixels))
        assertArrayEquals(lower, unpack(bottom.pixels))
        assertArrayEquals(merged, unpack(result.composite))
        assertArrayEquals(byteArrayOf(0x11, 0x88.toByte(), 1, 0xbb.toByte(), 0xbb.toByte(), 0xbb.toByte()),
            top.pixels.copyPlane(ProPsdPixels.RED))
        assertArrayEquals(byteArrayOf(1, 2, 3), result.resources.single().dataBytes())
        assertTrue(result.notes.any { it.layerId == topId && it.detail.contains("lclr") })
    }

    @Test
    fun writerEmitsAdobeSectionsAndRoundTripsExactPixelsIdsResourcesAndNoFlattening() {
        val project = read(external())
        fun encoded(): ByteArray = ByteArrayOutputStream().also { ProPsdCodec.write(project, it) }.toByteArray()
        val first = encoded()
        assertArrayEquals(first, encoded())
        DataInputStream(ByteArrayInputStream(first)).use { input ->
            assertEquals("8BPS", ascii(input, 4))
            assertEquals(1, input.readUnsignedShort())
            assertArrayEquals(ByteArray(6), input.readNBytes(6))
            assertEquals(4, input.readUnsignedShort())
            assertEquals(2, input.readInt())
            assertEquals(3, input.readInt())
            assertEquals(8, input.readUnsignedShort())
            assertEquals(3, input.readUnsignedShort())
            assertEquals(0, input.readInt())
            val resources = input.readNBytes(input.readInt())
            assertTrue(resources.size > 20)
            val section = input.readNBytes(input.readInt())
            DataInputStream(ByteArrayInputStream(section)).use { layers ->
                assertEquals(section.size - 8, layers.readInt())
                assertEquals(-2, layers.readShort().toInt())
                assertEquals(-2, layers.readInt())
                assertEquals(2, layers.readInt())
                assertEquals(-1, layers.readInt())
                assertEquals(4, layers.readInt())
                assertEquals(3, layers.readUnsignedShort())
                repeat(3) { index ->
                    assertEquals(index, layers.readShort().toInt())
                    assertEquals(4, layers.readInt())
                }
                assertEquals("8BIM", ascii(layers, 4))
                assertEquals("smud", ascii(layers, 4))
                assertEquals(255, layers.readUnsignedByte())
                assertEquals(0, layers.readUnsignedByte())
                assertEquals(8, layers.readUnsignedByte())
                assertEquals(0, layers.readUnsignedByte())
                layers.skipNBytes(layers.readInt().toLong())
                assertEquals(3, layers.readInt())
                assertEquals(-1, layers.readInt())
                assertEquals(5, layers.readInt())
                assertEquals(2, layers.readInt())
                assertEquals(4, layers.readUnsignedShort())
                repeat(4) { index ->
                    assertEquals(listOf(0, 1, 2, -1)[index], layers.readShort().toInt())
                    assertEquals(8, layers.readInt())
                }
                assertEquals("8BIM", ascii(layers, 4))
                assertEquals("mul ", ascii(layers, 4))
                assertEquals(179, layers.readUnsignedByte())
                assertEquals(0, layers.readUnsignedByte())
                assertEquals(11, layers.readUnsignedByte())
            }
            assertEquals(0, input.readUnsignedShort())
            for (component in listOf(16, 8, 0, 24)) {
                val oracle = merged.map { (it ushr component).toByte() }.toByteArray()
                assertArrayEquals(oracle, input.readNBytes(oracle.size))
            }
            assertEquals(-1, input.read())
        }
        val reread = read(first)
        assertEquals(project.size, reread.size)
        assertEquals(project.layers, reread.layers)
        assertEquals(project.composite, reread.composite)
        assertEquals(project.resources, reread.resources)
        assertEquals(project.selectedIds, reread.selectedIds)
        assertArrayEquals(upper, unpack(reread.layers.last().pixels))
    }

    @Test
    fun unsupportedRecordTypesStayExplicitAndBadSectionsNeverReadPastTheirBounds() {
        expect(external(blend = "diss"), "blend mode", topId)
        expect(external(clipping = 1), "clipping", topId)
        expect(external(unsupportedTag = "TySh"), "TySh", topId)
        expect(external(unsupportedTag = "lsct"), "group", topId)
        expect(external(userMask = true), "user mask", topId)
        expect(external(compression = 9), "compression", topId)
        expect(external(brokenRow = true), "PackBits", topId)
        expect(external(duplicateIds = true), "identities")
        expect(external().copyOf(27), "truncated")
        expect(external().also { ByteBuffer.wrap(it).putInt(30, Int.MAX_VALUE) }, "image resources")
        expect(external().also { ByteBuffer.wrap(it).putShort(22, 16.toShort()) }, "8-bit RGB")
    }

    @Test
    fun cancellationAndStraightPlaneOwnershipDoNotPermitPartialOrMutableResults() {
        val source = external()
        var checks = 0
        assertTrue(runCatching {
            ProPsdCodec.read(ByteArrayInputStream(source)) {
                if (++checks == 4) throw CancellationException("stop reading")
            }
        }.exceptionOrNull() is CancellationException)
        val originalPlane = byteArrayOf(9)
        val pixels = ProPsdPixels.fromPlanes(ProPixelSize(1, 1),
            mapOf(0 to originalPlane, 1 to byteArrayOf(11), 2 to byteArrayOf(13), -1 to byteArrayOf(0)))
        originalPlane[0] = 0
        pixels.copyPlane(0)?.set(0, 19)
        assertEquals(0x00090b0d, unpack(pixels).single())
        assertTrue(runCatching {
            ProPsdPixels.fromPlanes(ProPixelSize(1, 1), mapOf(0 to byteArrayOf(1), 1 to byteArrayOf(2)))
        }.isFailure)
    }

    @Test
    fun adobeZipStreamsPreserveEveryStraightChannelAndIndependentMergedRows() {
        val known = read(external())
        for (code in 2..3) {
            val document = read(external(compression = code, previewCompression = code))
            assertEquals(known.layers, document.layers)
            assertEquals(known.selectedIds, document.selectedIds)
            assertEquals(known.composite, document.composite)
            assertArrayEquals(upper, unpack(document.layers.last().pixels))
            assertArrayEquals(merged, unpack(document.composite))
            assertEquals(0x00112233, unpack(document.layers.last().pixels).first())
            assertEquals(0x11bb00aa, unpack(document.layers.last().pixels).last())
        }
    }

    @Test
    fun exactZipStreamRejectsWrongSamplesAndEndsWithoutAffectingLegacySectionPadding() {
        val size = ProPixelSize(3, 2)
        val bytes = byteArrayOf(-6, 12, 3, -24, 65, 9)
        val valid = zlib(bytes)
        fun input(body: ByteArray) = ProPsdInput.read(ByteArrayInputStream(byteArrayOf(0, 2) + body)) {}
        fun layer(body: ByteArray) = ProPsdChannelCodec.layer(input(body), size, topId) {}
        assertArrayEquals(bytes, layer(valid))
        assertArrayEquals(bytes, layer(valid + 0.toByte()))
        fun reject(body: ByteArray, reason: String) {
            val failure = assertThrows(ProPsdRejected::class.java) { layer(body) }
            assertEquals(topId.takeUnless { reason == "trailing bytes" || reason == "Invalid padding" }, failure.layerId)
            assertTrue("Expected $reason, got $failure", failure.message.orEmpty().contains(reason, ignoreCase = true))
        }
        reject(valid.copyOf(valid.size - 1), "truncated")
        reject(valid.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }, "checksum")
        reject(zlib(bytes.copyOf(bytes.size - 1)), "fewer samples")
        reject(zlib(bytes + 7.toByte()), "exceeds")
        reject(zlib(bytes, byteArrayOf(11, 12, 13)), "preset dictionary")
        reject(valid + valid, "trailing bytes")
        reject(valid + 9.toByte(), "Invalid padding")
        val merged = zlib(bytes + bytes + bytes)
        assertEquals(size, ProPsdChannelCodec.composite(input(merged), size, listOf(0, 1, 2)) {}.size)
        assertThrows(ProPsdRejected::class.java) {
            ProPsdChannelCodec.composite(input(merged + 0.toByte()), size, listOf(0, 1, 2)) {}
        }
    }

    @Test
    fun cancellationInterruptsRealMultiChunkZipBeforeItReturnsAPlane() {
        val size = ProPixelSize(301, 301)
        val inputBytes = ByteArray(size.pixelCount.toInt()).also { java.util.Random(72).nextBytes(it) }
        val data = byteArrayOf(0, 2) + zlib(inputBytes)
        assertTrue(data.size > 64 * 1024)
        var checks = 0
        val result = runCatching {
            val input = ProPsdInput.read(ByteArrayInputStream(data)) {}
            ProPsdChannelCodec.layer(input, size, topId) {
                if (++checks == 2) throw CancellationException("stop in ZIP decode")
            }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(2, checks)
    }

    private fun expect(source: ByteArray, reason: String, layer: Int? = null) {
        val error = runCatching { read(source) }.exceptionOrNull()
        assertTrue("Expected $reason, got $error", error is ProPsdRejected)
        assertTrue("Expected $reason, got $error", error?.message?.contains(reason, ignoreCase = true) == true)
        assertEquals(layer, (error as ProPsdRejected).layerId)
    }

    private fun read(bytes: ByteArray) = ProPsdCodec.read(ByteArrayInputStream(bytes))

    private fun unpack(pixels: ProPsdPixels): IntArray {
        val output = IntArray(pixels.size.pixelCount.toInt())
        val row = IntArray(pixels.size.width)
        for (y in 0 until pixels.size.height) {
            pixels.copyArgbRow(y, row)
            row.copyInto(output, y * pixels.size.width)
        }
        return output
    }

    /** An independent fixture authored from the Adobe PSD wire table. */
    private fun external(
        blend: String = "mul ", clipping: Int = 0, unsupportedTag: String? = null,
        userMask: Boolean = false, compression: Int = 1, brokenRow: Boolean = false, duplicateIds: Boolean = false,
        previewCompression: Int = 1
    ): ByteArray = data {
        writeBytes("8BPS")
        writeShort(1)
        write(ByteArray(6))
        writeShort(4)
        writeInt(2)
        writeInt(3)
        writeShort(8)
        writeShort(3)
        writeInt(0)
        withSize(data {
            fixtureResource(1008, byteArrayOf(1, 2, 3))
            fixtureResource(1069, data { writeShort(1); writeInt(topId) })
        })
        val topChannels = listOf(-1 to 24, 2 to 0, 0 to 16, 1 to 8).map { (id, shift) ->
            id to channelData(upper, shift, 3, compression, brokenRow)
        }
        val lowChannels = listOf(0 to 16, 1 to 8, 2 to 0).map { (id, shift) ->
            id to channelData(lower, shift, 2, 0)
        }
        val layers = data {
            writeShort(-2)
            fixtureRecord(-2, 2, -1, 4, lowChannels, "smud", 255, 0, 8, data {
                writeInt(0)
                writeInt(0)
                pascalLayer("Lower")
                tag("lyid", data { writeInt(if (duplicateIds) topId else lowerId) })
            })
            fixtureRecord(3, -1, 5, 2, topChannels, blend, 179, clipping, 11, data {
                if (userMask) withSize(byteArrayOf(9)) else writeInt(0)
                withSize(data { repeat(8) { writeInt(0x0000ffff) } })
                pascalLayer("Old name")
                tag("luni", data {
                    val name = "Top 🖌"
                    writeInt(name.length)
                    write(name.toByteArray(Charsets.UTF_16BE))
                })
                tag("lyid", data { writeInt(topId) })
                tag("lspf", data { writeInt(Int.MIN_VALUE) })
                tag("GZid", uuid.toByteArray(Charsets.US_ASCII))
                tag("lclr", ByteArray(8))
                unsupportedTag?.let { tag(it, data { writeInt(1) }) }
            })
            (lowChannels + topChannels).forEach { (_, bytes) -> write(bytes) }
        }
        withSize(data {
            val padded = layers + ByteArray((4 - layers.size % 4) % 4)
            withSize(padded)
            writeInt(0)
        })
        writeShort(previewCompression)
        val samples = listOf(16, 8, 0, 24).flatMap { shift -> merged.map { (it ushr shift).toByte() } }.toByteArray()
        if (previewCompression == 1) {
            val previewRows = samples.asList().chunked(3).map { row -> byteArrayOf(2) + row.toByteArray() }
            previewRows.forEach { writeShort(it.size) }
            previewRows.forEach { write(it) }
        } else write(zlib(if (previewCompression == 3) deltaRows(samples, 3) else samples))
    }

    private fun channelData(
        values: IntArray, shift: Int, width: Int, code: Int, brokenRow: Boolean = false
    ): ByteArray = data {
        writeShort(code)
        val samples = values.map { (it ushr shift).toByte() }
        when (code) {
            0 -> write(samples.toByteArray())
            1 -> {
                val runs = samples.chunked(width).map { row ->
                    when {
                        brokenRow -> byteArrayOf(width.toByte()) + row.toByteArray()
                        row.distinct().size == 1 -> byteArrayOf((1 - width).toByte(), row.first())
                        else -> byteArrayOf((width - 1).toByte()) + row.toByteArray()
                    }
                }
                runs.forEach { writeShort(it.size) }
                runs.forEach { write(it) }
            }
            2 -> write(zlib(samples.toByteArray()))
            3 -> write(zlib(deltaRows(samples.toByteArray(), width)))
        }
    }

    private fun deltaRows(samples: ByteArray, width: Int) = ByteArray(samples.size) { index ->
        if (index % width == 0) samples[index] else (samples[index] - samples[index - 1]).toByte()
    }

    private fun zlib(samples: ByteArray, dictionary: ByteArray? = null): ByteArray {
        val deflater = Deflater()
        return try {
            dictionary?.let { deflater.setDictionary(it) }
            ByteArrayOutputStream().also { bytes ->
                DeflaterOutputStream(bytes, deflater).use { it.write(samples) }
            }.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun DataOutputStream.fixtureRecord(
        top: Int, left: Int, bottom: Int, right: Int, channels: List<Pair<Int, ByteArray>>,
        blend: String, opacity: Int, clipping: Int, flags: Int, extra: ByteArray
    ) {
        writeInt(top)
        writeInt(left)
        writeInt(bottom)
        writeInt(right)
        writeShort(channels.size)
        channels.forEach { (id, data) -> writeShort(id); writeInt(data.size) }
        writeBytes("8BIM")
        writeBytes(blend)
        writeByte(opacity)
        writeByte(clipping)
        writeByte(flags)
        writeByte(0)
        withSize(extra)
    }

    private fun DataOutputStream.pascalLayer(name: String) {
        writeByte(name.length)
        writeBytes(name)
        repeat((4 - ((name.length + 1) % 4)) % 4) { writeByte(0) }
    }

    private fun DataOutputStream.fixtureResource(id: Int, bytes: ByteArray) {
        writeBytes("8BIM")
        writeShort(id)
        writeShort(0)
        withSize(bytes)
        if (bytes.size % 2 > 0) writeByte(0)
    }

    private fun DataOutputStream.tag(key: String, bytes: ByteArray) {
        writeBytes("8BIM")
        writeBytes(key)
        withSize(bytes)
        if (bytes.size % 2 > 0) writeByte(0)
    }

    private fun DataOutputStream.withSize(content: ByteArray) {
        writeInt(content.size)
        write(content)
    }

    private fun ascii(input: DataInputStream, n: Int): String = String(input.readNBytes(n), Charsets.US_ASCII)

    private fun data(write: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().also { DataOutputStream(it).use(write) }.toByteArray()
}
