package com.greenezone.gzphotoeditor.editor

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Standard UTF-8 JPEG APP1 XMP. Extended packets are outside this bounded metadata route. */
internal object RegularJpegXmp {
    private val main = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.US_ASCII)
    private val extended = "http://ns.adobe.com/xmp/extension/\u0000".toByteArray(Charsets.US_ASCII)
    private val exif = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII)
    private const val PREFIX = 0xff
    private const val SOI = 0xffd8
    private const val EOI = 0xffd9
    private const val SOS = 0xda
    private const val APP0 = 0xe0
    private const val APP1 = 0xe1
    private const val MAX_HEADER_BYTES = 8 * 1024 * 1024
    private const val MAX_HEADER_MARKERS = 512
    private const val MAX_COPY_BYTES = 120L * 1024 * 1024
    // Includes a full Catalog copyright notice after XML escaping, plus credit and usage terms.
    internal const val MAX_WRITTEN_PACKET_BYTES = 20 * 1024

    /** Reads one bounded standard packet and stops after the first scan header. */
    fun read(source: InputStream, checkActive: () -> Unit = {}): ByteArray? {
        var packet: ByteArray? = null
        walkHeader(DataInputStream(source), checkActive) { marker, _, size, bytes ->
            if (marker == APP1 && bytes.startsWith(size, extended)) {
                throw IOException("Extended JPEG XMP is unsupported.")
            }
            if (marker == APP1 && bytes.startsWith(size, main)) {
                if (packet != null || size == main.size) throw IOException("Invalid or repeated JPEG XMP packet.")
                packet = bytes.copyOfRange(main.size, size)
            }
        }
        return packet
    }

    /**
     * Inserts a standard packet into a freshly encoded JPEG stage and retains the exact
     * original segments and scan bytes. Both streams are borrowed for this operation.
     */
    fun write(source: InputStream, destination: OutputStream, packet: ByteArray, checkActive: () -> Unit = {}) {
        require(packet.size in 1..MAX_WRITTEN_PACKET_BYTES)
        val input = DataInputStream(source)
        val output = DataOutputStream(destination)
        var inserted = false
        var written = 2L
        checkActive()
        output.writeShort(SOI)
        walkHeader(input, checkActive) { marker, prefixCount, size, bytes ->
            val isExif = marker == APP1 && bytes.startsWith(size, exif)
            if (marker == APP1 && (bytes.startsWith(size, main) || bytes.startsWith(size, extended))) {
                throw IOException("The JPEG stage already contains an XMP packet.")
            }
            if (!inserted && marker != APP0 && !isExif) {
                output.writeShort(PREFIX shl 8 or APP1)
                output.writeShort(2 + main.size + packet.size)
                output.write(main)
                output.write(packet)
                written += 4 + main.size + packet.size
                inserted = true
            }
            repeat(prefixCount) { output.writeByte(PREFIX) }
            output.writeByte(marker)
            output.writeShort(size + 2)
            output.write(bytes, 0, size)
            written += prefixCount + 3 + size
        }
        val tail = ByteArray(64 * 1024)
        var lastTwoBytes = 0
        while (true) {
            checkActive()
            val count = input.read(tail)
            if (count < 0) break
            if (count == 0 || written + count > MAX_COPY_BYTES) {
                throw IOException("The staged JPEG exceeds the metadata export limit.")
            }
            val previous = if (count == 1) lastTwoBytes and 255 else tail[count - 2].toInt() and 255
            lastTwoBytes = previous shl 8 or (tail[count - 1].toInt() and 255)
            output.write(tail, 0, count)
            written += count
        }
        if (lastTwoBytes != EOI) throw IOException("The staged JPEG is incomplete.")
        checkActive()
    }

    internal fun walkHeader(
        input: DataInputStream,
        checkActive: () -> Unit,
        onSegment: (marker: Int, prefixCount: Int, size: Int, bytes: ByteArray) -> Unit
    ) {
        checkActive()
        if (input.readUnsignedShort() != SOI) throw IOException("JPEG start marker is missing.")
        val buffer = ByteArray(65_533)
        var headerBytes = 2
        repeat(MAX_HEADER_MARKERS) {
            checkActive()
            if (input.readUnsignedByte() != PREFIX) throw IOException("Invalid JPEG marker prefix.")
            var prefixCount = 1
            var marker = input.readUnsignedByte()
            while (marker == PREFIX) {
                if (++prefixCount > 4_096) throw IOException("Too many JPEG padding bytes.")
                marker = input.readUnsignedByte()
            }
            if (marker == 0 || marker == 1 || marker in 0xd0..0xd9) {
                throw IOException("Unexpected JPEG marker before the image scan.")
            }
            val size = input.readUnsignedShort() - 2
            if (size !in 0..buffer.size || marker == SOS && size < 6) {
                throw IOException("Invalid JPEG segment length.")
            }
            headerBytes += prefixCount + 3 + size
            if (headerBytes > MAX_HEADER_BYTES) throw IOException("The JPEG metadata header exceeds the supported size.")
            input.readFully(buffer, 0, size)
            onSegment(marker, prefixCount, size, buffer)
            if (marker == SOS) return
        }
        throw IOException("The JPEG has too many header segments.")
    }

    private fun ByteArray.startsWith(size: Int, prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
}
