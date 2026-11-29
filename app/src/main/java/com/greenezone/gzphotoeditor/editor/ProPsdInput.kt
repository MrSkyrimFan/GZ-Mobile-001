package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.Inflater

/** Bounds every nested PSD section before any child reader can access it. */
internal class ProPsdInput private constructor(
    private val data: ByteArray,
    private var position: Int,
    private val end: Int
) {
    val remaining: Int get() = end - position

    fun u8(): Int {
        ensure(1)
        return data[position++].toInt() and 255
    }

    fun i8(): Int = u8().toByte().toInt()
    fun u16(): Int = (u8() shl 8) or u8()
    fun i16(): Int = u16().toShort().toInt()
    fun i32(): Int = (u8() shl 24) or (u8() shl 16) or (u8() shl 8) or u8()

    fun count(limit: Int, record: String): Int {
        val value = i32()
        requirePsd(value in 0..limit, "The PSD $record exceeds its declared length.")
        return value
    }

    fun code(): String = String(bytes(4), Charsets.US_ASCII)

    fun bytes(count: Int): ByteArray {
        ensure(count)
        val result = data.copyOfRange(position, position + count)
        position += count
        return result
    }

    fun readInto(destination: ByteArray, offset: Int, count: Int) {
        ensure(count)
        data.copyInto(destination, offset, position, position + count)
        position += count
    }

    fun supplyInflater(inflater: Inflater, offset: Int, limit: Int): Int {
        ensure(offset)
        val count = minOf(remaining - offset, limit)
        if (count > 0) inflater.setInput(data, position + offset, count)
        return count
    }

    fun skip(count: Int) {
        ensure(count)
        position += count
    }

    fun slice(count: Int): ProPsdInput {
        ensure(count)
        val child = ProPsdInput(data, position, position + count)
        position += count
        return child
    }

    fun pascal(alignment: Int): ByteArray {
        val count = u8()
        val name = bytes(count)
        val remainder = (count + 1) % alignment
        if (remainder != 0) skip(alignment - remainder)
        return name
    }

    fun zeroPadding(limit: Int, record: String) {
        requirePsd(remaining <= limit, "Unexpected trailing bytes in the PSD $record.")
        while (remaining > 0) requirePsd(u8() == 0, "Invalid padding in the PSD $record.")
    }

    private fun ensure(count: Int) {
        requirePsd(count in 0..remaining, "The PSD is truncated or contains an inconsistent section length.")
    }

    companion object {
        fun read(input: InputStream, checkActive: () -> Unit): ProPsdInput {
            val payload = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            var size = 0
            while (true) {
                checkActive()
                val bytes = input.read(buffer)
                if (bytes < 0) break
                requirePsd(bytes > 0 && bytes <= ProPsdLimits.MAX_FILE_BYTES - size, "The PSD exceeds its file byte budget.")
                size += bytes
                payload.write(buffer, 0, bytes)
            }
            val all = payload.toByteArray()
            return ProPsdInput(all, 0, all.size)
        }
    }
}

internal object ProPsdChannelCodec {
    private const val RAW = 0
    private const val RLE = 1
    private const val ZIP = 2
    private const val ZIP_PREDICTION = 3

    fun layer(input: ProPsdInput, size: ProPixelSize, id: Int?, checkActive: () -> Unit): ByteArray {
        val compression = input.u16()
        val pixels = when (compression) {
            RAW -> raw(input, size, checkActive)
            RLE -> {
                val counts = IntArray(size.height) { input.u16() }
                unpack(input, size, counts, 0, checkActive)
            }
            ZIP, ZIP_PREDICTION -> ProPsdZipChannels.read(input, size, 1, compression == ZIP_PREDICTION,
                id, checkActive).single()
            else -> throw ProPsdRejected("This PSD layer uses unsupported channel compression ($compression).", id)
        }
        input.zeroPadding(1, "layer pixel channel")
        return pixels
    }

    fun composite(
        input: ProPsdInput, size: ProPixelSize, ids: List<Int>, checkActive: () -> Unit
    ): ProPsdPixels {
        val compression = input.u16()
        val pixels = when (compression) {
            RAW -> ids.associateWith { raw(input, size, checkActive) }
            RLE -> {
                val counts = IntArray(size.height * ids.size) { input.u16() }
                ids.mapIndexed { index, channel ->
                    channel to unpack(input, size, counts, index * size.height, checkActive)
                }.toMap()
            }
            ZIP, ZIP_PREDICTION -> ids.zip(ProPsdZipChannels.read(input, size, ids.size,
                compression == ZIP_PREDICTION, null, checkActive)).toMap()
            else -> throw ProPsdRejected("This PSD merged preview uses unsupported compression ($compression).")
        }
        input.zeroPadding(0, "merged pixel data")
        return ProPsdPixels.takeOwned(size, pixels)
    }

    private fun raw(input: ProPsdInput, size: ProPixelSize, checkActive: () -> Unit): ByteArray {
        val result = ByteArray(size.pixelCount.toInt())
        var offset = 0
        while (offset < result.size) {
            checkActive()
            val count = minOf(64 * 1024, result.size - offset)
            input.readInto(result, offset, count)
            offset += count
        }
        return result
    }

    private fun unpack(
        input: ProPsdInput, size: ProPixelSize, counts: IntArray, first: Int, checkActive: () -> Unit
    ): ByteArray {
        val result = ByteArray(size.pixelCount.toInt())
        for (y in 0 until size.height) {
            checkActive()
            val count = counts[first + y]
            requirePsd(count in 1..size.width * 2 + 16, "A PSD PackBits row exceeds its encoded bound.")
            val run = input.slice(count)
            var cursor = y * size.width
            val end = cursor + size.width
            while (cursor < end && run.remaining > 0) {
                val code = run.i8()
                when {
                    code >= 0 -> {
                        val length = code + 1
                        requirePsd(length <= end - cursor, "A PSD PackBits literal crosses its row.")
                        run.readInto(result, cursor, length)
                        cursor += length
                    }
                    code > -128 -> {
                        val length = 1 - code
                        requirePsd(length <= end - cursor, "A PSD PackBits run crosses its row.")
                        val value = run.u8().toByte()
                        result.fill(value, cursor, cursor + length)
                        cursor += length
                    }
                    else -> Unit
                }
            }
            requirePsd(cursor == end, "A PSD PackBits row decoded too few samples.")
            while (run.remaining > 0) {
                val code = run.u8()
                requirePsd(code == 128 || (code == 0 && run.remaining == 0), "A PSD PackBits row has extra samples.")
            }
        }
        return result
    }
}
