package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal object ProOraZip {
    private const val END = 0x06054b50L
    private const val CENTRAL = 0x02014b50L
    private const val LOCAL = 0x04034b50L
    private const val DESCRIPTOR = 0x08074b50L
    private const val KNOWN_FLAGS = 0x080e
    private const val HAS_DESCRIPTOR = 0x0008
    private const val BUFFER_SIZE = 32 * 1024

    private data class Record(
        val name: String, val offset: Int, val unpacked: Int, val packed: Int,
        val flags: Int, val method: Int, val crc: Long
    )

    fun read(input: InputStream, checkActive: () -> Unit): LinkedHashMap<String, ByteArray> {
        // RFC ZIP needs both the local files and its central directory. Staged bytes are
        // bounded and stay in memory, so no untrusted filenames are materialized as paths.
        val raw = readBounded(input, ProOraLimits.MAX_ARCHIVE_BYTES.toInt(), checkActive)
        val directory = directory(raw, checkActive)
        val outputs = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(raw), Charsets.UTF_8).use { source ->
            for (record in directory) {
                checkActive()
                val entry = source.nextEntry ?: throw ProOraRejected("An OpenRaster ZIP local entry is missing.")
                rejectUnless(entry.name == record.name && entry.method == record.method,
                    "OpenRaster ZIP entries disagree with their central directory.")
                val bytes = readBounded(source, record.unpacked, checkActive)
                source.closeEntry()
                val crc = CRC32().apply { update(bytes) }.value
                rejectUnless(bytes.size == record.unpacked && crc == record.crc && entry.crc == record.crc,
                    "An OpenRaster ZIP resource failed its integrity check.")
                if (entry.isDirectory) {
                    rejectUnless(bytes.isEmpty(), "An OpenRaster directory contains invalid file data.")
                } else outputs[entry.name] = bytes
            }
            rejectUnless(source.nextEntry == null, "The OpenRaster ZIP has an unindexed local entry.")
        }
        rejectUnless(outputs[ProOraLimits.MIME_PATH]?.contentEquals(ProOraLimits.MIME.toByteArray(Charsets.US_ASCII)) == true,
            "The file does not declare the OpenRaster MIME type.")
        return outputs
    }

    private fun directory(raw: ByteArray, checkActive: () -> Unit): List<Record> {
        val firstEnd = maxOf(0, raw.size - (65_535 + 22))
        var end = raw.size - 22
        while (end >= firstEnd && (raw.uint(end) != END || end + 22 + raw.ushort(end + 20) != raw.size)) end--
        rejectUnless(end >= firstEnd, "The OpenRaster ZIP central directory is missing.")
        rejectUnless(raw.ushort(end + 4) == 0 && raw.ushort(end + 6) == 0 &&
            raw.ushort(end + 8) == raw.ushort(end + 10), "Multi-disk OpenRaster ZIP files are unsupported.")
        val count = raw.ushort(end + 10)
        val central = raw.uint(end + 16)
        val centralSize = raw.uint(end + 12)
        rejectUnless(count in 4..ProOraLimits.MAX_ENTRIES && central < end && central + centralSize == end.toLong(),
            "The OpenRaster ZIP directory has invalid limits.")
        var cursor = central.toInt()
        var expanded = 0L
        val names = mutableSetOf<String>()
        val records = ArrayList<Record>(count)
        repeat(count) {
            checkActive()
            rejectUnless(cursor <= end - 46 && raw.uint(cursor) == CENTRAL,
                "The OpenRaster ZIP directory is malformed.")
            val flags = raw.ushort(cursor + 8)
            val method = raw.ushort(cursor + 10)
            val crc = raw.uint(cursor + 16)
            val packed = raw.uint(cursor + 20)
            val unpacked = raw.uint(cursor + 24)
            val length = raw.ushort(cursor + 28)
            val extra = raw.ushort(cursor + 30)
            val comment = raw.ushort(cursor + 32)
            val offset = raw.uint(cursor + 42)
            val next = cursor + 46 + length + extra + comment
            rejectUnless(flags and KNOWN_FLAGS.inv() == 0 &&
                method in setOf(ZipEntry.STORED, ZipEntry.DEFLATED) && raw.ushort(cursor + 34) == 0 &&
                length in 1..160 && next <= end && offset < central &&
                unpacked <= ProOraLimits.MAX_ENTRY_BYTES && packed <= ProOraLimits.MAX_ARCHIVE_BYTES,
                "The OpenRaster ZIP uses unsupported features or exceeds its resource budget.")
            val name = String(raw, cursor + 46, length, Charsets.UTF_8)
            val file = name.removeSuffix("/")
            rejectUnless(ProOraLimits.safePath(file) && names.add(file),
                "The OpenRaster ZIP has an unsafe or duplicate resource name.")
            expanded += unpacked
            rejectUnless(expanded <= ProOraLimits.MAX_ARCHIVE_BYTES, "The expanded OpenRaster ZIP is too large.")
            when (name) {
                ProOraLimits.MIME_PATH -> rejectUnless(unpacked == ProOraLimits.MIME.length.toLong(),
                    "The OpenRaster MIME entry is malformed.")
                ProOraLimits.STACK_PATH -> rejectUnless(unpacked in 1..ProOraLimits.MAX_XML_BYTES.toLong(),
                    "The OpenRaster layer stack exceeds its XML budget.")
            }
            records += Record(name, offset.toInt(), unpacked.toInt(), packed.toInt(), flags, method, crc)
            cursor = next
        }
        rejectUnless(cursor == end, "The OpenRaster ZIP central directory length is invalid.")
        records.sortBy(Record::offset)
        val first = records.first()
        rejectUnless(first.offset == 0 && first.name == ProOraLimits.MIME_PATH && first.method == ZipEntry.STORED,
            "An OpenRaster file must begin with its uncompressed MIME entry.")
        for ((index, record) in records.withIndex()) {
            val next = records.getOrNull(index + 1)?.offset ?: central.toInt()
            checkLocal(raw, record, next)
        }
        return records
    }

    private fun checkLocal(raw: ByteArray, record: Record, next: Int) {
        val offset = record.offset
        rejectUnless(next > offset && offset <= next - 30 && raw.uint(offset) == LOCAL &&
            raw.ushort(offset + 6) == record.flags && raw.ushort(offset + 8) == record.method,
            "An OpenRaster ZIP local header does not match its index.")
        val names = raw.ushort(offset + 26)
        val extra = raw.ushort(offset + 28)
        val data = offset + 30L + names + extra
        val tail = data + record.packed
        rejectUnless(names in 1..160 && tail <= next && String(raw, offset + 30, names, Charsets.UTF_8) == record.name,
            "An OpenRaster ZIP local resource overlaps or differs from its index.")
        if (record.flags and HAS_DESCRIPTOR == 0) {
            rejectUnless(tail == next.toLong() && raw.uint(offset + 14) == record.crc &&
                raw.uint(offset + 18) == record.packed.toLong() && raw.uint(offset + 22) == record.unpacked.toLong(),
                "An OpenRaster ZIP has inconsistent local resource sizes.")
        } else {
            val length = next - tail.toInt()
            rejectUnless(length == 12 || (length == 16 && raw.uint(tail.toInt()) == DESCRIPTOR),
                "An OpenRaster ZIP data record is malformed.")
            val start = if (length == 16) tail.toInt() + 4 else tail.toInt()
            rejectUnless(raw.uint(start) == record.crc && raw.uint(start + 4) == record.packed.toLong() &&
                raw.uint(start + 8) == record.unpacked.toLong(), "An OpenRaster ZIP data record does not match its index.")
        }
    }

    private fun readBounded(input: InputStream, maximum: Int, checkActive: () -> Unit): ByteArray {
        val output = ByteArrayOutputStream(minOf(maximum, BUFFER_SIZE))
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            checkActive()
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) throw ProOraRejected("The OpenRaster source stopped supplying bytes.")
            rejectUnless(count <= maximum - output.size(), "An OpenRaster resource exceeds its byte budget.")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    fun writeBytes(zip: ZipOutputStream, name: String, bytes: ByteArray) =
        write(zip, name, bytes.size, { it.update(bytes) }, { it.write(bytes) })

    fun write(
        zip: ZipOutputStream, name: String, size: Int,
        crc: (CRC32) -> Unit, transfer: (OutputStream) -> Unit
    ) {
        val entry = ZipEntry(name).apply {
            method = ZipEntry.STORED
            time = 0L
            this.size = size.toLong()
            compressedSize = size.toLong()
            this.crc = CRC32().also(crc).value
        }
        zip.putNextEntry(entry)
        transfer(zip)
        zip.closeEntry()
    }

    private fun ByteArray.ushort(offset: Int): Int =
        (this[offset].toInt() and 255) or ((this[offset + 1].toInt() and 255) shl 8)
    private fun ByteArray.uint(offset: Int): Long =
        ushort(offset).toLong() or (ushort(offset + 2).toLong() shl 16)
}
