package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RegularDngPreviewTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun preservesExactBaselineJpegFromLittleEndianStripAndBigEndianTile() {
        val jpeg = baselineJpeg()
        for ((order, tile) in listOf(ByteOrder.LITTLE_ENDIAN to false, ByteOrder.BIG_ENDIAN to true)) {
            val preview = open(previewDng(jpeg, order, tile))
            assertEquals(16, preview.width)
            assertEquals(8, preview.height)
            assertEquals(6, preview.orientation)
            assertArrayEquals(jpeg, preview.encoded)
        }
    }

    @Test fun rejectsAlternateOrRawRoleMissingDngSignatureAndUnsupportedColorProfile() {
        val jpeg = baselineJpeg()
        assertRejects(previewDng(jpeg, role = 0))
        assertRejects(previewDng(jpeg, role = 65537))
        assertRejects(previewDng(jpeg, previewColorSpace = 3))
        assertRejects(previewDng(jpeg).also { it[VersionValueOffset] = 2 })
        val duplicateAuthority = "ICC_PROFILE\u0000".encodeToByteArray() + byteArrayOf(1, 1) +
            PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.SRGB)
        val app2 = ByteBuffer.allocate(4).putShort(0xffe2.toShort())
            .putShort((duplicateAuthority.size + 2).toShort()).array()
        val tagged = jpeg.copyOfRange(0, 2) + app2 + duplicateAuthority + jpeg.copyOfRange(2, jpeg.size)
        assertRejects(previewDng(tagged))
    }

    @Test fun rejectsOverlappingAndCyclicDirectoriesTruncatedOrMismatchedJpeg() {
        val jpeg = baselineJpeg()
        assertRejects(previewDng(jpeg).copyOf(174))
        assertRejects(previewDng(jpeg, segmentOffset = 8))
        assertRejects(previewDng(jpeg, segmentOffset = 0x7fffffff))
        assertRejects(previewDng(jpeg, width = 17))
        assertRejects(previewDng(jpeg.copyOf(jpeg.size - 1)))
        assertRejects(previewDng(jpeg + byteArrayOf(0, 0)))
        assertRejects(previewDng(jpeg, childOffset = 8))
        assertRejects(previewDng(jpeg, declaredSegments = 2))
        assertRejects(previewDng(jpeg.also { data ->
            val sof = data.indices.first { it + 1 < data.size && data[it] == 0xff.toByte() &&
                data[it + 1] == 0xc0.toByte() }
            data[sof + 1] = 0xc3.toByte()
        }))
    }

    @Test fun checksCancellationAndContainerBoundsBeforeAllocatingJpegBytes() {
        val source = files.newFile().apply { writeBytes(previewDng(baselineJpeg())) }
        assertThrows(IllegalStateException::class.java) {
            RegularDngPreview.extract(source) { error("canceled before directory scan") }
        }
        RandomAccessFile(source, "rw").use { it.setLength(RegularDngPreview.MAX_CONTAINER_BYTES + 1) }
        assertThrows(IllegalArgumentException::class.java) { RegularDngPreview.extract(source) }
    }

    private fun assertRejects(bytes: ByteArray) {
        assertThrows(RuntimeException::class.java) { open(bytes) }
    }

    private fun open(bytes: ByteArray): RegularDngPreview.Jpeg =
        RegularDngPreview.extract(files.newFile().apply { writeBytes(bytes) })

    private fun previewDng(
        jpeg: ByteArray,
        order: ByteOrder = ByteOrder.LITTLE_ENDIAN,
        tile: Boolean = false,
        role: Int = 1,
        width: Int = 16,
        segmentOffset: Int = JpegOffset,
        previewColorSpace: Int = 2,
        childOffset: Int? = null,
        declaredSegments: Int = 1
    ): ByteArray {
        val data = ByteBuffer.allocate(JpegOffset + jpeg.size).order(order)
        data.put(if (order == ByteOrder.LITTLE_ENDIAN) 0x49.toByte() else 0x4d.toByte())
        data.put(data.get(0)).putShort(42).putInt(8)
        val entries = sortedMapOf(
            254 to longValue(role), 256 to longValue(width), 257 to longValue(8),
            258 to Entry(3, 3, { buffer -> buffer.putInt(BitsOffset) }),
            259 to shortValue(7), 262 to shortValue(6), 274 to shortValue(6),
            277 to shortValue(3), 284 to shortValue(1),
            50970 to longValue(previewColorSpace)
        )
        if (tile) {
            entries[322] = longValue(width)
            entries[323] = longValue(8)
            entries[324] = longValue(segmentOffset)
            entries[325] = longValue(jpeg.size)
        } else {
            entries[273] = Entry(4, declaredSegments) { it.putInt(segmentOffset) }
            entries[278] = longValue(8)
            entries[279] = longValue(jpeg.size)
        }
        entries[50706] = Entry(1, 4) { it.put(byteArrayOf(1, 7, 0, 0)) }
        if (childOffset != null) entries[330] = longValue(childOffset)
        data.putShort(entries.size.toShort())
        for ((tag, field) in entries) {
            data.putShort(tag.toShort()).putShort(field.kind.toShort()).putInt(field.count)
            field.emit(data)
        }
        data.putInt(0)
        data.position(BitsOffset)
        repeat(3) { data.putShort(8) }
        data.position(JpegOffset)
        data.put(jpeg)
        return data.array()
    }

    private data class Entry(val kind: Int, val count: Int, val emit: (ByteBuffer) -> Unit)
    private fun longValue(value: Int) = Entry(4, 1) { it.putInt(value) }
    private fun shortValue(value: Int) = Entry(3, 1) { it.putShort(value.toShort()).putShort(0) }

    private fun baselineJpeg(): ByteArray {
        val file = ByteArrayOutputStream()
        DataOutputStream(file).use { output ->
            fun segment(marker: Int, body: ByteArray) {
                output.writeShort(0xff00 or marker)
                output.writeShort(body.size + 2)
                output.write(body)
            }
            output.writeShort(0xffd8)
            // One Q table; one code 0 per category-zero DC table and AC end-of-block table.
            segment(0xdb, byteArrayOf(0) + ByteArray(64) { 1 })
            segment(0xc0, byteArrayOf(8, 0, 8, 0, 16, 3, 1, 17, 0, 2, 17, 0, 3, 17, 0))
            val counts = byteArrayOf(1) + ByteArray(15)
            segment(0xc4, byteArrayOf(0) + counts + byteArrayOf(0) + byteArrayOf(16) + counts + byteArrayOf(0))
            segment(0xda, byteArrayOf(3, 1, 0, 2, 0, 3, 0, 0, 63, 0))
            output.write(byteArrayOf(0, 15)) // 6 flat component blocks, two 0 bits each, four JPEG pad ones
            output.writeShort(0xffd9)
        }
        return file.toByteArray()
    }

    private companion object {
        const val BitsOffset = 240
        const val JpegOffset = 246
        const val VersionValueOffset = 162
    }
}
