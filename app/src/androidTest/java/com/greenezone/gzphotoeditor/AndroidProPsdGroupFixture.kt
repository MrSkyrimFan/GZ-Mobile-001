package com.greenezone.gzphotoeditor

import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs

/** Photoshop section placement built independently of the production PSD writer. */
internal object AndroidProPsdGroupFixture {
    data class FolderMask(
        val left: Int, val top: Int, val right: Int, val bottom: Int,
        val outside: Int = 255, val flags: Int = 0, val sample: Int = 128, val mixed: Boolean = false,
        val samples: List<Int>? = null, val density: Int? = null, val parameterFlags: Int = 1
    ) {
        val pixelCount: Int get() = (right - left) * (bottom - top)

        init {
            require(samples == null || (!mixed && samples.size == pixelCount && samples.all { it in 0..255 }))
        }
    }

    data class Entry(
        val id: Int,
        val name: String,
        val type: Int,
        val left: Int = 0,
        val color: Int = 0,
        val opacity: Int = 255,
        val flags: Int = if (type == 0) 8 else 0x18,
        val sectionBlend: String = "norm",
        val neutralDualTags: Boolean = false,
        val clipping: Int = 0,
        val blendClipsAsGroup: Int? = null,
        val transparentLeftColumns: Int = 0,
        val width: Int = 16,
        val height: Int = 16,
        val folderMask: FolderMask? = null,
        val recordBlend: String = "norm"
    )

    fun entries(): List<Entry> = listOf(
        Entry(11, "Red base", 0, 0, Color.RED),
        Entry(21, "</Layer group>", 3),
        Entry(12, "Half green", 0, 8, Color.argb(128, 0, 255, 0)),
        Entry(22, "</Layer group>", 3),
        Entry(13, "Half blue", 0, 16, Color.argb(128, 0, 0, 255)),
        Entry(22, "Inner folder", 2),
        Entry(21, "Outer folder", 1)
    )

    fun entriesWithOpacity(outerOpacity: Int, innerOpacity: Int): List<Entry> = entries().map { entry ->
        when (entry.type) {
            1 -> entry.copy(opacity = outerOpacity)
            2 -> entry.copy(opacity = innerOpacity)
            else -> entry
        }
    }

    fun bytes(
        entries: List<Entry> = entries(), canvasWidth: Int = 32, canvasHeight: Int = 32,
        zipComposite: Boolean = false, resources: Map<Int, ByteArray> = emptyMap()
    ): ByteArray {
        val info = build {
            writeShort(-entries.size)
            for (entry in entries) {
                val leaf = entry.type == 0
                writeInt(if (leaf) 8 else 0)
                writeInt(entry.left)
                writeInt(if (leaf) 8 + entry.height else 0)
                writeInt(if (leaf) entry.left + entry.width else 0)
                val folderMask = entry.folderMask
                writeShort(if (folderMask == null) 4 else 5)
                for (id in listOf(-1, 0, 1, 2)) {
                    writeShort(id)
                    writeInt(if (leaf) entry.width * entry.height + 2 else 2)
                }
                if (folderMask != null) {
                    writeShort(-2)
                    writeInt(folderMask.pixelCount + 2)
                }
                writeBytes("8BIM")
                writeBytes(entry.recordBlend)
                writeByte(entry.opacity)
                writeByte(entry.clipping)
                writeByte(entry.flags)
                writeByte(0)
                val name = entry.name.toByteArray(Charsets.US_ASCII)
                val extra = build {
                    if (folderMask == null) writeInt(0) else {
                        writeInt(20)
                        writeInt(folderMask.top)
                        writeInt(folderMask.left)
                        writeInt(folderMask.bottom)
                        writeInt(folderMask.right)
                        writeByte(folderMask.outside)
                        writeByte(folderMask.flags)
                        val density = folderMask.density
                        if (density == null) writeShort(0) else {
                            writeByte(folderMask.parameterFlags)
                            writeByte(density)
                        }
                    }
                    writeInt(0)
                    writeByte(name.size)
                    write(name)
                    repeat((4 - (name.size + 1) % 4) % 4) { writeByte(0) }
                    writeBytes("8BIMlyid")
                    writeInt(4)
                    writeInt(entry.id)
                    entry.blendClipsAsGroup?.let { value ->
                        writeBytes("8BIMclbl")
                        writeInt(4)
                        writeByte(value)
                        write(ByteArray(3))
                    }
                    if (leaf && entry.neutralDualTags) {
                        for (key in listOf("lsct", "lsdk")) {
                            writeBytes("8BIM$key")
                            writeInt(4)
                            writeInt(0)
                        }
                    } else if (!leaf) {
                        writeBytes("8BIMlsct")
                        writeInt(12)
                        writeInt(entry.type)
                        writeBytes("8BIM")
                        writeBytes(entry.sectionBlend)
                    }
                }
                writeInt(extra.size)
                write(extra)
            }
            for (entry in entries) {
                for (shift in listOf(24, 16, 8, 0)) {
                    writeShort(0)
                    if (entry.type == 0) {
                        write(ByteArray(entry.width * entry.height) { index ->
                            if (index % entry.width < entry.transparentLeftColumns) 0.toByte()
                            else (entry.color ushr shift).toByte()
                        })
                    }
                }
                entry.folderMask?.let { mask ->
                    writeShort(0)
                    write(ByteArray(mask.pixelCount) { index ->
                        (mask.samples?.get(index) ?: if (mask.mixed && index == mask.pixelCount - 1) {
                            mask.sample xor 1
                        } else mask.sample).toByte()
                    })
                }
            }
        }
        val layerInfo = if (info.size % 2 == 0) info else info + 0.toByte()
        val imageResources = build {
            resources.forEach { (id, bytes) ->
                writeBytes("8BIM")
                writeShort(id)
                writeShort(0)
                writeInt(bytes.size)
                write(bytes)
                if (bytes.size % 2 != 0) writeByte(0)
            }
        }
        return build {
            writeBytes("8BPS")
            writeShort(1)
            write(ByteArray(6))
            writeShort(4)
            writeInt(canvasHeight)
            writeInt(canvasWidth)
            writeShort(8)
            writeShort(3)
            writeInt(0)
            writeInt(imageResources.size)
            write(imageResources)
            writeInt(layerInfo.size + 8)
            writeInt(layerInfo.size)
            write(layerInfo)
            writeInt(0)
            writeShort(if (zipComposite) 2 else 0)
            val samples = 4 * canvasWidth * canvasHeight
            if (!zipComposite) write(ByteArray(samples))
            else {
                val packed = ByteArrayOutputStream()
                DeflaterOutputStream(packed).use { deflate ->
                    val zeros = ByteArray(4096)
                    var remaining = samples
                    while (remaining > 0) {
                        val count = minOf(remaining, zeros.size)
                        deflate.write(zeros, 0, count)
                        remaining -= count
                    }
                }
                packed.writeTo(this)
            }
        }
    }

    data class LayerHeader(
        val sectionType: Int, val opacity: Int, val flags: Int, val clipping: Int = 0,
        val maskHeader: List<Int>? = null, val maskChannelSize: Int? = null, val hasNativeId: Boolean = false,
        val maskSamples: List<Int>? = null,
        val recordBlend: String = "norm",
        val sectionBlend: String? = null,
        val maskTailBytes: List<Int>? = null
    )

    fun rawSectionTypes(bytes: ByteArray): List<Int> = rawLayerHeaders(bytes).map { it.sectionType }

    /** Inspect the encoded layer headers without calling the production PSD reader. */
    fun rawLayerHeaders(
        bytes: ByteArray, includeFolderSamples: Boolean = false, includeRasterSamples: Boolean = false
    ): List<LayerHeader> {
        val data = ByteBuffer.wrap(bytes)
        fun skip(count: Int) { data.position(data.position() + count) }
        fun code() = ByteArray(4).also { data.get(it) }.toString(Charsets.US_ASCII)
        skip(26)
        val color = data.int
        skip(color)
        val resources = data.int
        skip(resources)
        skip(8)
        val count = abs(data.short.toInt())
        val inspected = List(count) {
            skip(16)
            val channels = List(data.short.toInt()) { data.short.toInt() to data.int }
            check(code() == "8BIM")
            val recordBlend = code()
            val opacity = data.get().toInt() and 255
            val clipping = data.get().toInt() and 255
            val flags = data.get().toInt() and 255
            skip(1)
            val extra = data.int
            val end = data.position() + extra
            val mask = data.int
            val (maskHeader, maskTailBytes) = if (mask == 20) {
                val bounds = List(4) { data.int }
                val fields = List(2) { data.get().toInt() and 255 }
                (bounds + fields) to List(2) { data.get().toInt() and 255 }
            } else {
                skip(mask)
                null to null
            }
            val ranges = data.int
            skip(ranges)
            val length = data.get().toInt() and 255
            skip(length + (4 - (length + 1) % 4) % 4)
            var type = 0
            var sectionBlend: String? = null
            var hasNativeId = false
            while (data.position() < end) {
                skip(4)
                val key = data.int
                val bytesInTag = data.int
                if (key == 0x475a6964) hasNativeId = true
                if (key == 0x6c736374) {
                    type = data.int
                    if (bytesInTag >= 12) {
                        check(code() == "8BIM")
                        sectionBlend = code()
                        skip(bytesInTag - 12)
                    } else skip(bytesInTag - 4)
                } else skip(bytesInTag)
                if (bytesInTag % 2 != 0) skip(1)
            }
            LayerHeader(type, opacity, flags, clipping, maskHeader, channels.singleOrNull { it.first == -2 }?.second,
                hasNativeId, recordBlend = recordBlend, sectionBlend = sectionBlend, maskTailBytes = maskTailBytes) to channels
        }
        return inspected.map { (header, channels) ->
            if (!includeFolderSamples && !includeRasterSamples) header
            else {
                var samples: List<Int>? = null
                val inspect = (includeFolderSamples && header.sectionType in 1..2) ||
                    (includeRasterSamples && header.sectionType == 0)
                for ((channel, length) in channels) {
                    if (channel == -2 && inspect) {
                        check(data.short.toInt() == 0)
                        samples = List(length - 2) { data.get().toInt() and 255 }
                    } else skip(length)
                }
                header.copy(maskSamples = samples)
            }
        }
    }

    /** Read an uncompressed planar composite pixel directly from the standard PSD sections. */
    fun rawCompositePixel(bytes: ByteArray, x: Int, y: Int): Int {
        val input = ByteBuffer.wrap(bytes)
        val channels = input.getShort(12).toInt()
        val height = input.getInt(14)
        val width = input.getInt(18)
        check(channels in 3..4 && x in 0 until width && y in 0 until height)
        input.position(26)
        repeat(3) {
            val sectionLength = input.int
            input.position(input.position() + sectionLength)
        }
        check(input.short.toInt() == 0)
        val pixels = input.position()
        fun sample(channel: Int): Int =
            input.get(pixels + channel * width * height + y * width + x).toInt() and 255
        return Color.argb(if (channels == 4) sample(3) else 255, sample(0), sample(1), sample(2))
    }

    private fun build(write: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().also { bytes -> DataOutputStream(bytes).use { it.write() } }.toByteArray()
}
