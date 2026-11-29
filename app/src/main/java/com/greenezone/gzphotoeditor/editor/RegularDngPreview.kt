package com.greenezone.gzphotoeditor.editor

import java.io.File
import java.io.RandomAccessFile

/** Explicitly rendered DNG previews. The raw IFD never supplies display pixels here. */
internal object RegularDngPreview {
    const val MAX_CONTAINER_BYTES = 128L * 1024 * 1024
    private const val MAX_JPEG_BYTES = 8 * 1024 * 1024
    private const val MAX_EDGE = 4096
    private const val MAX_PIXELS = 8_000_000L

    data class Jpeg(
        val width: Int, val height: Int, val orientation: Int, val encoded: ByteArray
    )

    fun extract(source: File, checkActive: () -> Unit = {}): Jpeg =
        RandomAccessFile(source, "r").use { file ->
            DirectoryTree(file, checkActive).primary()
        }

    private data class Range(val offset: Long, val bytes: Long) {
        val end: Long get() = offset + bytes
        fun overlaps(other: Range) = offset < other.end && other.offset < end
    }

    private data class Field(val type: Int, val count: Long, val valueAt: Long)
    private data class Candidate(val width: Int, val height: Int, val orientation: Int, val range: Range) {
        val area get() = width.toLong() * height
    }

    private class DirectoryTree(val file: RandomAccessFile, val checkActive: () -> Unit) {
        private val length = file.length()
        private val structure = mutableListOf(Range(0, 8))
        private val fieldStorage = mutableListOf<Range>()
        private val seen = mutableSetOf<Long>()
        private var littleEndian = false

        fun primary(): Jpeg {
            require(length in 8..MAX_CONTAINER_BYTES) { "This DNG preview file exceeds the supported size." }
            file.seek(0)
            littleEndian = when (file.readUnsignedShort()) {
                0x4949 -> true
                0x4d4d -> false
                else -> error("The file does not contain a TIFF byte-order marker.")
            }
            require(short() == 42) { "The embedded preview reader supports classic DNG only." }
            val rootOffset = unsignedInt()
            val root = directory(rootOffset)
            val version = readVersion(requireNotNull(root[50706]) { "This file is missing its DNG version." })
            val backwards = root[50707]?.let(::readVersion) ?: (version and 0xffff0000L)
            require(version in 0x01000000L..0x01070100L && backwards in 0x01000000L..version) {
                "This DNG version is unsupported for embedded preview."
            }
            val rootOrientation = scalar(root, 274, 1, type = 3) ?: 1
            require(rootOrientation in 1..8)

            val queue = ArrayDeque<Map<Int, Field>>()
            queue.add(root)
            val candidates = mutableListOf<Candidate>()
            while (queue.isNotEmpty()) {
                checkActive()
                val fields = queue.removeFirst()
                if (scalar(fields, 254, type = 4) == 1L) candidate(fields, rootOrientation.toInt())?.let(candidates::add)
                val children = fields[330]?.let { values(it, 1, 8, 4, 13) }.orEmpty()
                children.forEach { queue.addLast(directory(it)) }
            }
            require(candidates.isNotEmpty()) { "No supported primary JPEG preview was found in this DNG." }
            // Prefer the largest supported primary rendering. IFD order breaks equal-size ties.
            for (candidate in candidates.sortedByDescending(Candidate::area).take(3)) {
                require(structure.none { it.overlaps(candidate.range) } && fieldStorage.none { it.overlaps(candidate.range) }) {
                    "The preview overlaps DNG metadata."
                }
                checkActive()
                val encoded = ByteArray(candidate.range.bytes.toInt())
                file.seek(candidate.range.offset)
                file.readFully(encoded)
                if (isBaselineJpeg(encoded, candidate.width, candidate.height, checkActive)) {
                    return Jpeg(candidate.width, candidate.height, candidate.orientation, encoded)
                }
            }
            error("No complete supported JPEG preview was found in this DNG.")
        }

        private fun directory(offset: Long): Map<Int, Field> {
            checkActive()
            require(offset >= 8 && offset % 2 == 0L && seen.size < 32 && seen.add(offset)) {
                "The DNG preview directory tree is invalid."
            }
            requireRange(offset, 2)
            file.seek(offset)
            val count = short()
            require(count in 1..256) { "The DNG directory contains too many entries." }
            val directory = requireRange(offset, 6L + count * 12L)
            require(structure.none { it.overlaps(directory) } && fieldStorage.none { it.overlaps(directory) }) {
                "DNG directory entries overlap."
            }
            structure += directory
            val fields = LinkedHashMap<Int, Field>(count)
            repeat(count) {
                val tag = short()
                val type = short()
                val size = unsignedInt()
                val valueAt = file.filePointer
                require(fields.put(tag, Field(type, size, valueAt)) == null) { "Duplicate DNG directory tag." }
                file.seek(valueAt + 4)
            }
            require(unsignedInt() == 0L) { "Linked TIFF image directories are unsupported for DNG preview." }
            return fields
        }

        private fun candidate(fields: Map<Int, Field>, rootOrientation: Int): Candidate? {
            // No alternate rendering, extra sample, external table, or non-sRGB inference.
            if (scalar(fields, 259, type = 3) != 7L || scalar(fields, 262, type = 3) != 6L ||
                scalar(fields, 277, type = 3) != 3L || scalar(fields, 284, 1, type = 3) != 1L ||
                scalar(fields, 50970, 2, type = 4) != 2L || 347 in fields || 338 in fields || 34675 in fields) return null
            val bits = fields[258]?.let { values(it, 3, 3, 3) } ?: return null
            val sampleFormat = fields[339]?.let { values(it, 3, 3, 3) }
            if (bits.any { it != 8L } || sampleFormat?.any { it != 1L } == true) return null
            val w = scalar(fields, 256) ?: return null
            val h = scalar(fields, 257) ?: return null
            if (w !in 1L..MAX_EDGE.toLong() || h !in 1L..MAX_EDGE.toLong() || w * h > MAX_PIXELS) return null
            val orientation = scalar(fields, 274, rootOrientation.toLong(), type = 3) ?: return null
            require(orientation in 1..8)
            val hasStrips = 273 in fields || 278 in fields || 279 in fields
            val hasTiles = 322 in fields || 323 in fields || 324 in fields || 325 in fields
            if (hasStrips == hasTiles) return null
            val offset: Long
            val size: Long
            if (hasStrips) {
                // A TIFF strip can omit RowsPerStrip with the TIFF default of one logical strip.
                if ((scalar(fields, 278, 0xffffffffL) ?: return null) < h) return null
                offset = oneSegment(fields, 273) ?: return null
                size = oneSegment(fields, 279) ?: return null
            } else {
                if (scalar(fields, 322) != w || scalar(fields, 323) != h) return null
                offset = oneSegment(fields, 324) ?: return null
                size = oneSegment(fields, 325) ?: return null
            }
            if (size !in 64L..MAX_JPEG_BYTES.toLong()) return null
            return Candidate(w.toInt(), h.toInt(), orientation.toInt(), requireRange(offset, size))
        }

        private fun oneSegment(fields: Map<Int, Field>, tag: Int): Long? =
            fields[tag]?.takeIf { it.count == 1L }?.let { values(it, 1, 1, 3, 4).single() }

        private fun scalar(fields: Map<Int, Field>, tag: Int, default: Long? = null, type: Int? = null): Long? =
            fields[tag]?.let { field ->
                require(type == null || field.type == type) { "An embedded preview tag has an invalid type." }
                values(field, 1, 1, 3, 4).single()
            } ?: default

        private fun readVersion(field: Field): Long {
            require(field.type == 1 && field.count == 4L)
            file.seek(field.valueAt)
            return file.readInt().toLong() and 0xffffffffL
        }

        private fun values(field: Field, minimum: Int, maximum: Int, vararg types: Int): List<Long> {
            require(field.type in types && field.count in minimum.toLong()..maximum.toLong())
            val length = field.count * (if (field.type == 3) 2 else 4)
            file.seek(field.valueAt)
            if (length > 4L) {
                val data = requireRange(unsignedInt(), length)
                require(data.offset % 2L == 0L && structure.none { it.overlaps(data) } &&
                    fieldStorage.none { it != data && it.overlaps(data) }) {
                    "A DNG field overlaps other metadata."
                }
                if (data !in fieldStorage) fieldStorage += data
                file.seek(data.offset)
            }
            return List(field.count.toInt()) { if (field.type == 3) short().toLong() else unsignedInt() }
        }

        private fun requireRange(offset: Long, count: Long): Range {
            require(offset >= 0L && count > 0L && offset <= length - count) { "A DNG preview range is invalid." }
            return Range(offset, count)
        }

        private fun short(): Int {
            val v = file.readUnsignedShort()
            return if (!littleEndian) v else (v ushr 8) or ((v and 255) shl 8)
        }

        private fun unsignedInt(): Long {
            val v = file.readInt()
            return (if (!littleEndian) v else Integer.reverseBytes(v)).toLong() and 0xffffffffL
        }
    }

    private fun isBaselineJpeg(bytes: ByteArray, width: Int, height: Int, checkActive: () -> Unit): Boolean {
        fun u8(i: Int) = bytes[i].toInt() and 255
        fun u16(i: Int) = (u8(i) shl 8) or u8(i + 1)
        if (u16(0) != 0xffd8 || u16(bytes.size - 2) != 0xffd9) return false
        var next = 2
        var sawFrame = false
        var sawQuantization = false
        var sawHuffman = false
        var markers = 0
        val icc = "ICC_PROFILE\u0000".encodeToByteArray()
        val adobe = "Adobe".encodeToByteArray()
        val exif = "Exif\u0000\u0000".encodeToByteArray()
        while (next < bytes.size - 2 && ++markers <= 256) {
            checkActive()
            if (u8(next++) != 255) return false
            while (next < bytes.lastIndex && u8(next) == 255) {
                next++
                if (next % 32768 == 0) checkActive()
            }
            if (next >= bytes.size - 2) return false
            val marker = u8(next++)
            if (next >= bytes.size - 2 || marker !in 0xc0..0xfe) return false
            val length = u16(next)
            if (length < 2 || length > bytes.size - 2 - next) return false
            val data = next + 2
            val end = next + length
            when (marker) {
                0xc0 -> {
                    if (sawFrame || length != 17 || u8(data) != 8 || u16(data + 1) != height ||
                        u16(data + 3) != width || u8(data + 5) != 3) return false
                    sawFrame = true
                }
                0xc4 -> sawHuffman = true
                0xdb -> sawQuantization = true
                0xdd, 0xe0, in 0xe3..0xed, 0xef, 0xfe -> Unit
                0xe1 -> if (end - data >= exif.size && exif.indices.all { bytes[data + it] == exif[it] }) return false
                0xee -> if (end - data >= adobe.size && adobe.indices.all { bytes[data + it] == adobe[it] } &&
                    (end - data != 12 || u8(data + 11) != 1)) return false
                0xe2 -> if (end - data >= icc.size && icc.indices.all { bytes[data + it] == icc[it] }) return false
                0xda -> {
                    if (!sawFrame || !sawQuantization || !sawHuffman || length != 12 || u8(data) != 3) return false
                    return completeEntropy(bytes, end, checkActive)
                }
                else -> return false
            }
            next = end
        }
        return false
    }

    private fun completeEntropy(bytes: ByteArray, start: Int, checkActive: () -> Unit): Boolean {
        var next = start
        var remainingUntilCheck = 32 * 1024
        var sawSample = false
        while (next < bytes.size) {
            if (--remainingUntilCheck == 0) {
                checkActive()
                remainingUntilCheck = 32 * 1024
            }
            if (bytes[next++].toInt() and 255 != 255) {
                sawSample = true
                continue
            }
            val markerStart = next
            while (next < bytes.size && bytes[next].toInt() and 255 == 255) {
                next++
                if (--remainingUntilCheck == 0) {
                    checkActive()
                    remainingUntilCheck = 32 * 1024
                }
            }
            if (next == bytes.size) return false
            when (bytes[next++].toInt() and 255) {
                0 -> {
                    if (next != markerStart + 1) return false
                    sawSample = true
                }
                in 0xd0..0xd7 -> Unit
                0xd9 -> return sawSample && next == bytes.size
                else -> return false
            }
        }
        return false
    }
}
