package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CancellationException
import kotlin.math.abs

/** Adobe PSD v1, flat 8-bit RGB[A] plus aligned user masks with raw and PackBits input. */
internal object ProPsdCodec {
    const val MIME = "image/vnd.adobe.photoshop"

    private const val USER_MASK_CHANNEL = -2
    private const val USER_MASK_DISABLED = 2

    private data class Channel(val id: Int, val bytes: Int)
    private data class UserMaskHeader(val outside: Int, val enabled: Boolean)
    private data class Record(
        val id: Int?, val name: String, val x: Int, val y: Int, val size: ProPixelSize,
        val channels: List<Channel>, val opacity: Int, val visible: Boolean,
        val blend: ProBlend, val protection: Int, val nativeId: String?, val extraNotes: List<String>,
        val userMask: UserMaskHeader?
    )

    fun read(input: InputStream, checkActive: () -> Unit = {}): ProPsdDocument {
        try {
            val data = ProPsdInput.read(input, checkActive)
            requirePsd(data.code() == "8BPS" && data.u16() == 1, "This is not a supported PSD version 1 file.")
            requirePsd(data.bytes(6).all { it == 0.toByte() }, "The PSD header contains invalid reserved bytes.")
            val channelCount = data.u16()
            requirePsd(channelCount in 3..4, "This PSD has unsupported composite channels.")
            val height = data.i32()
            val width = data.i32()
            val size = size(width.toLong(), height.toLong(), "artboard")
            requirePsd(data.u16() == 8 && data.u16() == 3, "This PSD needs 8-bit RGB color.")
            requirePsd(data.count(0, "RGB color mode data") == 0, "Unexpected PSD RGB color data.")
            val resourceSection = data.slice(data.count(ProPsdLimits.MAX_RESOURCE_BYTES + 24 * 1024, "image resources"))
            val (resources, selectedIds) = resources(resourceSection, checkActive)
            val maskSection = data.slice(data.count(ProPsdLimits.MAX_FILE_BYTES, "layer section"))
            val layerSection = maskSection.slice(maskSection.count(ProPsdLimits.MAX_FILE_BYTES, "layer info"))
            val signedCount = layerSection.i16()
            val layerCount = abs(signedCount)
            requirePsd(layerCount in 1..ProPsdLimits.MAX_LAYERS, "This PSD has no supported separate raster layers or exceeds their limit.")
            requirePsd((signedCount < 0) == (channelCount == 4),
                "This PSD contains unsupported extra alpha or spot-channel data.")
            var reservedBytes = size.pixelCount * channelCount
            var maskSamples = 0L
            val records = List(layerCount) { index ->
                checkActive()
                record(layerSection, index).also { layer ->
                    reservedBytes += layer.size.pixelCount * layer.channels.size
                    requirePsd(reservedBytes <= ProPsdLimits.MAX_DECODED_BYTES, "The PSD decoded raster budget was exceeded.", layer.id)
                    if (layer.userMask != null) {
                        maskSamples += layer.size.pixelCount
                        requirePsd(maskSamples <= ProImportedPixelMask.MAX_DOCUMENT_SAMPLES,
                            "The PSD exceeds Pro’s total editable mask size.", layer.id)
                    }
                }
            }
            val declared = records.mapNotNull { it.id }
            val nativeIds = records.mapNotNull { it.nativeId }
            requirePsd(declared.size == declared.toSet().size && nativeIds.size == nativeIds.toSet().size,
                "The PSD layer identities are ambiguous.")
            val used = declared.toMutableSet()
            var fallback = 1
            val notes = mutableListOf<ProPsdNote>()
            val decoded = records.map { record ->
                val id = record.id ?: run {
                    while (fallback in used) fallback++
                    fallback.also {
                        used += it
                        notes += ProPsdNote(record.name, "The PSD layer had no ID. A deterministic local ID was assigned.", it)
                    }
                }
                val planes = record.channels.associate { channel ->
                    checkActive()
                    val part = layerSection.slice(channel.bytes)
                    channel.id to try {
                        ProPsdChannelCodec.layer(part, record.size, id, checkActive)
                    } catch (failure: ProPsdRejected) {
                        throw ProPsdRejected("Layer ${record.name}: ${failure.message}", id)
                    }
                }
                record.extraNotes.forEach { notes += ProPsdNote(record.name, it, id) }
                val userMask = record.userMask?.let { header ->
                    ProPsdUserMask(ProImportedPixelMask(record.size, header.outside, planes.getValue(USER_MASK_CHANNEL)),
                        header.enabled)
                }
                ProPsdLayer(id, record.name, record.x, record.y,
                    ProPsdPixels.takeOwned(record.size, planes - USER_MASK_CHANNEL),
                    record.opacity, record.visible, record.blend, record.protection, record.nativeId, userMask)
            }
            layerSection.zeroPadding(3, "layer section")
            requirePsd(maskSection.count(0, "global mask") == 0, "This PSD has an unsupported global mask.")
            requirePsd(maskSection.remaining == 0, "This PSD has unsupported global layer records.")
            requirePsd(selectedIds.all { it in used }, "A PSD selection references an unknown layer.")
            val compositeIds = if (channelCount == 4) ProPsdPixels.rgbaIds else ProPsdPixels.rgbIds
            val composite = ProPsdChannelCodec.composite(data, size, compositeIds, checkActive)
            return ProPsdDocument(size, decoded, composite, selectedIds, resources, notes)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (unsupported: ProPsdRejected) {
            throw unsupported
        } catch (_: OutOfMemoryError) {
            throw ProPsdRejected("The PSD cannot be decoded within available memory.")
        } catch (_: Exception) {
            throw ProPsdRejected("The PSD header, layer records, or pixels could not be read.")
        }
    }

    private fun record(input: ProPsdInput, index: Int): Record {
        val top = input.i32()
        val left = input.i32()
        val bottom = input.i32()
        val right = input.i32()
        val size = size(right.toLong() - left, bottom.toLong() - top, "layer rectangle")
        requirePsd(left in -ProPsdLimits.MAX_OFFSET..ProPsdLimits.MAX_OFFSET &&
            top in -ProPsdLimits.MAX_OFFSET..ProPsdLimits.MAX_OFFSET, "A PSD layer position is outside its bounds.")
        val count = input.u16()
        requirePsd(count in 3..5, "A PSD layer uses unsupported masks or channel counts.")
        val channels = List(count) {
            val id = input.i16()
            val bytes = input.count(ProPsdLimits.MAX_FILE_BYTES, "layer channel")
            requirePsd(bytes >= 2, "A PSD layer pixel channel is incomplete.")
            Channel(id, bytes)
        }
        val ids = channels.map { it.id }.toSet()
        val colorIds = ids - USER_MASK_CHANNEL
        requirePsd(ids.size == count && (colorIds == ProPsdPixels.rgbIds.toSet() ||
            colorIds == ProPsdPixels.rgbaIds.toSet()), "A PSD layer uses unsupported or ambiguous pixel channels.")
        requirePsd(input.code() == "8BIM", "A PSD layer blend signature is invalid.")
        val blendCode = input.code()
        val opacity = input.u8()
        val clipping = input.u8()
        val flags = input.u8()
        requirePsd(input.u8() == 0, "The PSD layer filler is invalid.")
        val extra = input.slice(input.count(ProPsdLimits.MAX_RECORD_EXTRA_BYTES, "layer metadata"))
        val mask = extra.slice(extra.count(ProPsdLimits.MAX_RECORD_EXTRA_BYTES, "layer mask"))
        val ranges = extra.slice(extra.count(ProPsdLimits.MAX_RECORD_EXTRA_BYTES, "blend ranges"))
        val legacy = extra.pascal(4)
        val fields = taggedFields(extra)
        val id = fields["lyid"]?.let {
            val value = it.i32()
            requirePsd(value > 0 && it.remaining == 0, "A PSD layer ID is invalid.")
            value
        }
        val notes = mutableListOf<String>()
        val rawName = fields["luni"]?.let(::unicodeName) ?: String(legacy, Charsets.ISO_8859_1).also {
            if (legacy.any { value -> value.toInt() < 0 }) notes += "Legacy layer name bytes were interpreted as Latin-1."
        }
        val name = rawName.ifBlank { "Layer " + (index + 1) }
        requirePsd(ProPsdLimits.validName(name), "A PSD layer name is invalid.", id)
        val userMask = if (USER_MASK_CHANNEL in ids) {
            readUserMask(mask, name, id, left, top, right, bottom, size)
        } else {
            requirePsd(mask.remaining == 0, "Layer $name has unsupported user mask metadata without its pixel channel.", id)
            null
        }
        requirePsd(clipping == 0, "Layer $name has unsupported clipping.", id)
        requirePsd(flags and 0xc0 == 0 && (flags and 0x18 != 0x18), "Layer $name has unsupported pixel participation flags.", id)
        if (ranges.remaining != 0) {
            requirePsd(ranges.remaining % 8 == 0 && ranges.remaining <= 40,
                "Layer $name has unsupported blend ranges.", id)
            while (ranges.remaining > 0) requirePsd(ranges.i32() == 0x0000ffff,
                "Layer $name has an active blend range.", id)
        }
        val blend = ProPsdLimits.blends[blendCode]
            ?: throw ProPsdRejected("Layer $name uses unsupported blend mode $blendCode.", id)
        var protection = flags and 1
        var nativeId: String? = null
        for ((key, tag) in fields) when (key) {
            "lyid", "luni" -> Unit
            "lspf" -> {
                val value = tag.i32()
                requirePsd((value and Int.MAX_VALUE) in 0..7 && tag.remaining == 0,
                    "Layer $name has unsupported protection flags.", id)
                protection = protection or if (value < 0) 7 else value
            }
            "GZid" -> {
                val value = String(tag.bytes(tag.remaining), Charsets.US_ASCII)
                requirePsd(ProMath.validId(value), "Layer $name has an invalid native identity.", id)
                nativeId = value
            }
            "lsct", "lsdk" -> {
                requirePsd(tag.i32() == 0 && tag.remaining == 0, "Layer $name belongs to an unsupported PSD group.", id)
            }
            "lclr", "lnsr", "lyvr" -> {
                val bytes = if (key == "lclr") 8 else 4
                requirePsd(tag.remaining == bytes, "Layer $name has invalid $key metadata.", id)
                notes += "Layer metadata $key is kept by the original PSD."
            }
            "knko", "iOpa", "clbl", "infx" -> {
                val value = tag.u8()
                val allowed = when (key) {
                    "knko" -> value == 0
                    "iOpa" -> value == 255
                    else -> value in 0..1
                }
                requirePsd(allowed, "Layer $name has an active unsupported setting $key.", id)
                tag.zeroPadding(3, "layer setting $key")
            }
            else -> throw ProPsdRejected("Layer $name contains unsupported PSD record $key.", id)
        }
        return Record(id, name, left, top, size, channels, opacity, flags and 2 == 0, blend, protection, nativeId,
            notes, userMask)
    }

    private fun readUserMask(
        input: ProPsdInput, name: String, id: Int?,
        left: Int, top: Int, right: Int, bottom: Int, size: ProPixelSize
    ): UserMaskHeader {
        requirePsd(input.remaining == 20 && ProImportedPixelMask.supports(size),
            "Layer $name uses an unsupported or oversized pixel mask.", id)
        val maskTop = input.i32()
        val maskLeft = input.i32()
        val maskBottom = input.i32()
        val maskRight = input.i32()
        requirePsd(maskTop == top && maskLeft == left && maskBottom == bottom && maskRight == right,
            "Layer $name has a pixel mask with independent bounds.", id)
        val outside = input.u8()
        val flags = input.u8()
        requirePsd((outside == 0 || outside == 255) && (flags == 0 || flags == USER_MASK_DISABLED),
            "Layer $name has unsupported positioning or blending flags on its pixel mask.", id)
        input.zeroPadding(2, "user mask")
        return UserMaskHeader(outside, flags == 0)
    }

    private fun taggedFields(data: ProPsdInput): Map<String, ProPsdInput> {
        val tags = linkedMapOf<String, ProPsdInput>()
        while (data.remaining >= 12) {
            requirePsd(data.code() == "8BIM", "This PSD contains an unsupported layer information signature.")
            val key = data.code()
            val length = data.count(ProPsdLimits.MAX_RECORD_EXTRA_BYTES, "layer tag")
            requirePsd(key !in tags && tags.size < 24, "The PSD contains duplicate or excessive layer records.")
            tags[key] = data.slice(length)
            if (length % 2 != 0) data.skip(1)
        }
        data.zeroPadding(3, "layer metadata")
        return tags
    }

    private fun unicodeName(data: ProPsdInput): String {
        val count = data.count(ProPsdLimits.MAX_NAME + 1, "Unicode layer name")
        val text = Charsets.UTF_16BE.newDecoder().decode(java.nio.ByteBuffer.wrap(data.bytes(count * 2))).toString()
        data.zeroPadding(3, "Unicode layer name")
        return text.removeSuffix("\u0000")
    }

    private fun resources(
        input: ProPsdInput, checkActive: () -> Unit
    ): Pair<List<ProPsdImageResource>, List<Int>> {
        val resources = mutableListOf<ProPsdImageResource>()
        val ids = mutableSetOf<Int>()
        var selected = emptyList<Int>()
        var bytes = 0L
        while (input.remaining > 0) {
            checkActive()
            requirePsd(input.code() == "8BIM", "This PSD resource signature is unsupported.")
            val id = input.u16()
            requirePsd(ids.add(id) && ids.size <= ProPsdLimits.MAX_RESOURCES + 1,
                "The PSD contains duplicate or excessive document resources.")
            val name = input.pascal(2)
            val length = input.count(ProPsdLimits.MAX_RESOURCE_BYTES, "document resource")
            bytes += length
            requirePsd(bytes <= ProPsdLimits.MAX_RESOURCE_BYTES, "The PSD document resources exceed their decoded budget.")
            if (id == ProPsdLimits.SELECTION_RESOURCE) {
                val resource = input.slice(length)
                val count = resource.u16()
                requirePsd(count <= ProPsdLimits.MAX_LAYERS, "The PSD has too many selected layers.")
                selected = List(count) { resource.i32() }
                requirePsd(selected.all { it > 0 } && selected.size == selected.toSet().size,
                    "The PSD has invalid selected layer identities.")
                resource.zeroPadding(0, "selection resource")
            } else resources += ProPsdImageResource(id, name, input.bytes(length))
            if (length % 2 != 0) input.skip(1)
        }
        return resources to selected
    }

    private fun size(width: Long, height: Long, label: String): ProPixelSize {
        requirePsd(width in 1..ProPsdLimits.MAX_EDGE.toLong() && height in 1..ProPsdLimits.MAX_EDGE.toLong() &&
            width * height <= ProPsdLimits.MAX_PIXELS, "The PSD $label exceeds the pixel budget or is empty.")
        return ProPixelSize(width.toInt(), height.toInt())
    }

    fun write(project: ProPsdDocument, output: OutputStream, checkActive: () -> Unit = {}) {
        val paintOrder = project.layers
        val records = paintOrder.map { layer ->
            checkActive()
            encoded { writeRecord(layer) }
        }
        val resourceBytes = encoded {
            for (resource in project.resources) {
                checkActive()
                writeResource(resource.id, resource.nameBytes(), resource.dataBytes())
            }
            if (project.selectedIds.isNotEmpty()) {
                writeResource(ProPsdLimits.SELECTION_RESOURCE, byteArrayOf(), encoded {
                    writeShort(project.selectedIds.size)
                    project.selectedIds.forEach(::writeInt)
                })
            }
        }
        val layerBytes = 2L + records.sumOf { it.size.toLong() } + paintOrder.sumOf {
            it.pixels.byteCount + (it.userMask?.plane?.size?.pixelCount ?: 0L) + layerChannelIds(it).size * 2L
        }
        val paddedLayerBytes = layerBytes + layerBytes % 2
        val fullBytes = 26L + 4 + 4 + resourceBytes.size + 4 + 4 + paddedLayerBytes + 4 + 2 + project.composite.byteCount
        requirePsd(fullBytes <= ProPsdLimits.MAX_FILE_BYTES, "The complete PSD exceeds the file byte budget.")
        val data = DataOutputStream(output)
        data.writeBytes("8BPS")
        data.writeShort(1)
        data.write(ByteArray(6))
        data.writeShort(if (project.composite.hasAlpha) 4 else 3)
        data.writeInt(project.size.height)
        data.writeInt(project.size.width)
        data.writeShort(8)
        data.writeShort(3)
        data.writeInt(0)
        data.writeInt(resourceBytes.size)
        data.write(resourceBytes)
        data.writeInt((paddedLayerBytes + 8).toInt())
        data.writeInt(paddedLayerBytes.toInt())
        data.writeShort(if (project.composite.hasAlpha) -paintOrder.size else paintOrder.size)
        records.forEach { data.write(it) }
        for (layer in paintOrder) for (channel in layerChannelIds(layer)) {
            checkActive()
            data.writeShort(0)
            if (channel == USER_MASK_CHANNEL) data.write(requireNotNull(layer.userMask).plane.copySamples())
            else layer.pixels.writePlane(channel, data, checkActive)
        }
        if (layerBytes % 2 != 0L) data.writeByte(0)
        data.writeInt(0)
        data.writeShort(0)
        val compositeIds = if (project.composite.hasAlpha) ProPsdPixels.rgbaIds else ProPsdPixels.rgbIds
        compositeIds.forEach { project.composite.writePlane(it, data, checkActive) }
        data.flush()
    }

    private fun layerChannelIds(layer: ProPsdLayer): List<Int> {
        val ids = if (layer.pixels.hasAlpha) ProPsdPixels.rgbaIds else ProPsdPixels.rgbIds
        return if (layer.userMask == null) ids else ids + USER_MASK_CHANNEL
    }

    private fun DataOutputStream.writeRecord(layer: ProPsdLayer) {
        val pixels = layer.pixels.size
        writeInt(layer.y)
        writeInt(layer.x)
        writeInt(layer.y + pixels.height)
        writeInt(layer.x + pixels.width)
        val channels = layerChannelIds(layer)
        writeShort(channels.size)
        for (channel in channels) {
            writeShort(channel)
            writeInt(pixels.pixelCount.toInt() + 2)
        }
        writeBytes("8BIM")
        writeBytes(ProPsdLimits.blendKeys.getValue(layer.blend))
        writeByte(layer.opacity)
        writeByte(0)
        writeByte(8 or (if (layer.visible) 0 else 2) or (layer.protection and 1))
        writeByte(0)
        val extra = encoded {
            val userMask = layer.userMask
            if (userMask == null) writeInt(0) else {
                writeInt(20)
                writeInt(layer.y)
                writeInt(layer.x)
                writeInt(layer.y + pixels.height)
                writeInt(layer.x + pixels.width)
                writeByte(userMask.plane.outside)
                writeByte(if (userMask.enabled) 0 else USER_MASK_DISABLED)
                writeShort(0)
            }
            writeInt(0)
            writePascal(layer.name.map { if (it.code in 32..126) it else '?' }.joinToString("").toByteArray(Charsets.US_ASCII), 4)
            writeTag("luni", encoded {
                writeInt(layer.name.length + 1)
                write(layer.name.toByteArray(Charsets.UTF_16BE))
                writeShort(0)
            })
            writeTag("lyid", encoded { writeInt(layer.id) })
            if (layer.protection != 0) writeTag("lspf", encoded {
                writeInt(if (layer.protection == 7) Int.MIN_VALUE or 7 else layer.protection)
            })
            layer.nativeId?.let { writeTag("GZid", it.toByteArray(Charsets.US_ASCII)) }
        }
        writeInt(extra.size)
        write(extra)
    }

    private fun DataOutputStream.writeTag(key: String, bytes: ByteArray) {
        writeBytes("8BIM")
        writeBytes(key)
        writeInt(bytes.size)
        write(bytes)
        if (bytes.size % 2 != 0) writeByte(0)
    }

    private fun DataOutputStream.writeResource(id: Int, name: ByteArray, bytes: ByteArray) {
        writeBytes("8BIM")
        writeShort(id)
        writePascal(name, 2)
        writeInt(bytes.size)
        write(bytes)
        if (bytes.size % 2 != 0) writeByte(0)
    }

    private fun DataOutputStream.writePascal(bytes: ByteArray, alignment: Int) {
        writeByte(bytes.size)
        write(bytes)
        val remaining = (bytes.size + 1) % alignment
        if (remaining > 0) write(ByteArray(alignment - remaining))
    }

    private fun encoded(write: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().also { output -> DataOutputStream(output).use(write) }.toByteArray()
}
