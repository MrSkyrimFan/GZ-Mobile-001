package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CancellationException
import kotlin.math.abs

/** Adobe PSD v1, independent 8-bit RGB[A], absolute user masks and a bounded isolated folder subset. */
internal object ProPsdCodec {
    const val MIME = "image/vnd.adobe.photoshop"

    private const val USER_MASK_CHANNEL = -2
    private const val USER_MASK_DISABLED = 2
    private const val USER_MASK_PARAMETERS = 16
    private const val USER_MASK_DENSITY = 1
    private const val LAYER_HIDDEN = 0x02
    private const val GROUP_OPEN = 1
    private const val GROUP_CLOSED = 2
    private const val GROUP_BOUNDARY = 3

    private data class Channel(val id: Int, val bytes: Int)
    private data class SectionDivider(val type: Int, val compositing: ProGroupCompositing)
    private data class UserMaskHeader(val outside: Int, val enabled: Boolean, val density: Int = 255)
    private data class LayerMaskHeader(
        val offsetX: Int, val offsetY: Int, val size: ProPixelSize, val mask: UserMaskHeader
    )
    private data class FolderMaskHeader(
        val x: Int, val y: Int, val size: ProPixelSize, val mask: UserMaskHeader
    )
    private data class Record(
        val id: Int?, val name: String, val x: Int, val y: Int, val size: ProPixelSize?,
        val channels: List<Channel>, val opacity: Int, val visible: Boolean,
        val blend: ProBlend, val protection: Int, val nativeId: String?, val extraNotes: List<String>,
        val userMask: LayerMaskHeader?, val section: Int, val clipped: Boolean, val blendClipsAsGroup: Boolean,
        val folderMask: FolderMaskHeader?, val folderCompositing: ProGroupCompositing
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
            requirePsd(layerCount in 1..ProPsdLimits.MAX_LAYER_RECORDS,
                "This PSD has no supported separate raster layers or exceeds their limit.")
            requirePsd((signedCount < 0) == (channelCount == 4),
                "This PSD contains unsupported extra alpha or spot-channel data.")
            var reservedBytes = size.pixelCount * channelCount
            var maskSamples = 0L
            var maskExpansionScratch = 0L
            var leafCount = 0
            val records = List(layerCount) { index ->
                checkActive()
                record(layerSection, index, size).also { layer ->
                    val leaf = layer.size
                    if (leaf != null) {
                        requirePsd(++leafCount <= ProPsdLimits.MAX_LAYERS, "The PSD raster layer limit was exceeded.")
                        reservedBytes += leaf.pixelCount * layer.channels.size
                        requirePsd(reservedBytes <= ProPsdLimits.MAX_DECODED_BYTES, "The PSD decoded raster budget was exceeded.", layer.id)
                        layer.userMask?.let { mask ->
                            maskSamples += leaf.pixelCount
                            requirePsd(maskSamples <= ProImportedPixelMask.MAX_DOCUMENT_SAMPLES,
                                "The PSD exceeds Pro’s total editable mask size.", layer.id)
                            if (mask.size != leaf) maskExpansionScratch = maxOf(maskExpansionScratch, mask.size.pixelCount)
                        }
                    }
                    layer.folderMask?.let { mask ->
                        maskSamples += mask.size.pixelCount
                        reservedBytes += mask.size.pixelCount
                        requirePsd(maskSamples <= ProImportedPixelMask.MAX_DOCUMENT_SAMPLES,
                            "PSD folder ${layer.name} exceeds Pro’s total editable mask size.", layer.id)
                        requirePsd(reservedBytes <= ProPsdLimits.MAX_DECODED_BYTES,
                            "PSD folder ${layer.name} exceeds the decoded raster budget.", layer.id)
                    }
                }
            }
            requirePsd(reservedBytes + maskExpansionScratch <= ProPsdLimits.MAX_DECODED_BYTES,
                "The PSD decoded raster budget was exceeded while expanding an editable pixel mask.")
            requirePsd(leafCount > 0, "This PSD has no supported separate raster layers.")
            validateFolderOrder(records)
            val namedRecords = records.filter { it.section != GROUP_BOUNDARY }
            val declared = namedRecords.mapNotNull { it.id }
            val nativeIds = namedRecords.mapNotNull { it.nativeId }
            requirePsd(declared.size == declared.toSet().size && nativeIds.size == nativeIds.toSet().size,
                "The PSD layer identities are ambiguous.")
            val used = declared.toMutableSet()
            var fallback = 1
            val notes = mutableListOf<ProPsdNote>()
            val decoded = ArrayList<ProPsdLayer>(leafCount)
            val independentBlending = mutableSetOf<Int>()
            val stacks = mutableListOf(mutableListOf<ProPsdNode>())
            for (record in records) {
                checkActive()
                if (record.section == GROUP_BOUNDARY) {
                    record.channels.forEach { skipMarkerChannel(layerSection, it) }
                    stacks.add(mutableListOf())
                    continue
                }
                val id = record.id ?: run {
                    while (fallback in used) fallback++
                    fallback.also {
                        used += it
                        notes += ProPsdNote(record.name, "The PSD layer had no ID. A deterministic local ID was assigned.", it)
                    }
                }
                record.extraNotes.forEach { notes += ProPsdNote(record.name, it, id) }
                if (record.section != 0) {
                    val folderMask = readFolderChannels(layerSection, record, id, checkActive)
                    val children = stacks.removeAt(stacks.lastIndex)
                    stacks.last() += ProPsdFolder(id, record.name, children, record.nativeId,
                        expanded = record.section == GROUP_OPEN, opacity = record.opacity, visible = record.visible,
                        userMask = folderMask, compositing = record.folderCompositing)
                    continue
                }
                val clippingBase = if (record.clipped) {
                    val preceding = stacks.last().lastOrNull() as? ProPsdLayer
                        ?: throw ProPsdRejected(
                            "Layer ${record.name} needs an adjacent raster clipping base in the same folder.", id)
                    (preceding.clippingBase ?: preceding.id).also { base ->
                        requirePsd(record.blendClipsAsGroup && base !in independentBlending,
                            "Layer ${record.name} uses unsupported independent clipping blend behavior.", id)
                    }
                } else null
                if (!record.blendClipsAsGroup) independentBlending += id
                val leaf = requireNotNull(record.size)
                val planes = record.channels.associate { channel ->
                    checkActive()
                    val part = layerSection.slice(channel.bytes)
                    val channelSize = if (channel.id == USER_MASK_CHANNEL) requireNotNull(record.userMask).size else leaf
                    channel.id to try {
                        ProPsdChannelCodec.layer(part, channelSize, id, checkActive)
                    } catch (failure: ProPsdRejected) {
                        throw ProPsdRejected("Layer ${record.name}: ${failure.message}", id)
                    }
                }
                val userMask = record.userMask?.let { header ->
                    if (header.size != leaf) {
                        notes += ProPsdNote(record.name,
                            "The pixel mask uses full layer bounds in native work and PSD export. " +
                                "The original mask rectangle remains in the source PSD.", id)
                    }
                    layerMask(leaf, header, planes.getValue(USER_MASK_CHANNEL), checkActive)
                }
                val layer = ProPsdLayer(id, record.name, record.x, record.y,
                    ProPsdPixels.takeOwned(leaf, planes - USER_MASK_CHANNEL),
                    record.opacity, record.visible, record.blend, record.protection, record.nativeId, userMask, clippingBase)
                decoded += layer
                stacks.last() += layer
            }
            layerSection.zeroPadding(3, "layer section")
            requirePsd(maskSection.count(0, "global mask") == 0, "This PSD has an unsupported global mask.")
            requirePsd(maskSection.remaining == 0, "This PSD has unsupported global layer records.")
            val leafIds = decoded.mapTo(mutableSetOf()) { it.id }
            requirePsd(selectedIds.all { it in leafIds }, "A PSD selection references an unknown layer or unsupported folder.")
            val compositeIds = if (channelCount == 4) ProPsdPixels.rgbaIds else ProPsdPixels.rgbIds
            val composite = ProPsdChannelCodec.composite(data, size, compositeIds, checkActive)
            return ProPsdDocument(size, decoded, composite, selectedIds, resources, notes, roots = stacks.single())
                .also { it.validateClipping(checkActive) }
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

    private fun validateFolderOrder(records: List<Record>) {
        // PSD records are in paint order. A type-3 boundary opens collection;
        // the following named type-1/2 marker completes that folder.
        val childCounts = mutableListOf(0)
        var folders = 0
        for (record in records) when (record.section) {
            GROUP_BOUNDARY -> {
                requirePsd(childCounts.size <= ProLayerTree.MAX_GROUP_DEPTH && ++folders <= ProLayerTree.MAX_GROUPS,
                    "The PSD group count or nesting limit was exceeded.")
                childCounts += 0
            }
            GROUP_OPEN, GROUP_CLOSED -> {
                requirePsd(childCounts.size > 1 && childCounts.last() > 0,
                    "PSD group ${record.name} has no matching boundary or children.", record.id)
                childCounts.removeAt(childCounts.lastIndex)
                childCounts[childCounts.lastIndex]++
            }
            else -> childCounts[childCounts.lastIndex]++
        }
        requirePsd(childCounts.size == 1, "A PSD group boundary has no matching folder.")
    }

    private fun skipMarkerChannel(section: ProPsdInput, channel: Channel) {
        if (channel.bytes != 0) {
            val empty = section.slice(channel.bytes)
            requirePsd(empty.u16() in 0..1 && empty.remaining == 0, "A PSD group marker contains pixel data.")
        }
    }

    private fun readFolderChannels(
        section: ProPsdInput, record: Record, id: Int, checkActive: () -> Unit
    ): ProPsdFolderMask? {
        var result: ProPsdFolderMask? = null
        for (channel in record.channels) {
            checkActive()
            if (channel.id != USER_MASK_CHANNEL) {
                skipMarkerChannel(section, channel)
                continue
            }
            val header = requireNotNull(record.folderMask)
            val plane = try {
                ProPsdChannelCodec.layer(section.slice(channel.bytes), header.size, id, checkActive)
            } catch (failure: ProPsdRejected) {
                throw ProPsdRejected("PSD folder ${record.name}: ${failure.message}", id)
            }
            val first = plane.first()
            val outside = header.mask.outside
            val uniformSample = if (header.mask.density == 255 &&
                ProPsdFolderMask.supportsCoverage(outside, first.toInt() and 255)) {
                var uniform = true
                for (index in plane.indices) {
                    if ((index and 0x3fff) == 0) checkActive()
                    if (plane[index] != first) {
                        uniform = false
                        break
                    }
                }
                if (uniform) first.toInt() and 255 else null
            } else null
            checkActive()
            val raster = if (uniformSample == null) ProImportedPixelMask(header.size, outside, plane) else null
            result = ProPsdFolderMask(header.x, header.y, header.x + header.size.width, header.y + header.size.height,
                outside, uniformSample, header.mask.enabled, raster, density = header.mask.density)
        }
        return result
    }

    private fun record(input: ProPsdInput, index: Int, canvas: ProPixelSize): Record {
        val top = input.i32()
        val left = input.i32()
        val bottom = input.i32()
        val right = input.i32()
        requirePsd(left in -ProPsdLimits.MAX_OFFSET..ProPsdLimits.MAX_OFFSET &&
            top in -ProPsdLimits.MAX_OFFSET..ProPsdLimits.MAX_OFFSET, "A PSD layer position is outside its bounds.")
        val count = input.u16()
        requirePsd(count in 0..5, "A PSD layer uses unsupported masks or channel counts.")
        val channels = List(count) {
            val id = input.i16()
            val bytes = input.count(ProPsdLimits.MAX_FILE_BYTES, "layer channel")
            Channel(id, bytes)
        }
        val ids = channels.map { it.id }.toSet()
        val colorIds = ids - USER_MASK_CHANNEL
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
        val divider = fields["lsct"]?.let { readSection(it, name, id) }
        val section = divider?.type ?: 0
        val compositing = divider?.compositing ?: ProGroupCompositing.ISOLATED
        requirePsd(section == 0 || !fields.containsKey("lsdk"),
            "Layer $name contains ambiguous PSD group markers.", id)
        val size = if (section == 0) {
            requirePsd(count in 3..5, "A PSD layer uses unsupported masks or channel counts.", id)
            requirePsd(channels.all { it.bytes >= 2 }, "A PSD layer pixel channel is incomplete.", id)
            requirePsd(ids.size == count && (colorIds == ProPsdPixels.rgbIds.toSet() ||
                colorIds == ProPsdPixels.rgbaIds.toSet()), "A PSD layer uses unsupported or ambiguous pixel channels.", id)
            size(right.toLong() - left, bottom.toLong() - top, "layer rectangle")
        } else {
            val folder = section == GROUP_OPEN || section == GROUP_CLOSED
            requirePsd(left == 0 && top == 0 && right == 0 && bottom == 0 && ids.size == count &&
                channels.all { channel ->
                    if (channel.id == USER_MASK_CHANNEL) folder && channel.bytes >= 2
                    else channel.id in ProPsdPixels.rgbaIds && (channel.bytes == 0 || channel.bytes == 2)
                }, "PSD group $name contains unsupported group pixel or mask data.", id)
            requirePsd(section != GROUP_BOUNDARY || opacity == 255,
                "PSD group boundary $name has unsupported opacity.", id)
            null
        }
        val hasMask = USER_MASK_CHANNEL in ids
        val userMask = if (hasMask && size != null) {
            readUserMask(mask, name, id, left, top, right, bottom, size, canvas)
        } else null
        val folderMask = if (hasMask && size == null) readFolderMask(mask, name, id, canvas) else null
        requirePsd(hasMask || mask.remaining == 0,
            "Layer $name has unsupported user mask metadata without its pixel channel.", id)
        requirePsd(clipping in 0..1 && (clipping == 0 || section == 0),
            "Layer $name has an unsupported clipping flag or clipped folder.", id)
        requirePsd(flags and 0xc0 == 0 && (section != 0 || flags and 0x18 != 0x18),
            "Layer $name has unsupported pixel participation flags.", id)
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
        var blendClipsAsGroup = true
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
            "lsct" -> Unit
            "lsdk" -> requirePsd(tag.i32() == 0 && tag.remaining == 0,
                "Layer $name belongs to an unsupported PSD group.", id)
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
                if (key == "clbl") blendClipsAsGroup = value == 1
                tag.zeroPadding(3, "layer setting $key")
                if (value == 0 && key == "clbl") {
                    notes += "The independent clipped-layer blend setting remains only in the original PSD."
                }
                if (value == 0 && key == "infx") {
                    notes += "The interior-effects blend setting remains only in the original PSD."
                }
            }
            else -> throw ProPsdRejected("Layer $name contains unsupported PSD record $key.", id)
        }
        if (section != 0) requirePsd(blend == ProBlend.NORMAL && protection == 0,
            "PSD group $name has unsupported blend or protection.", id)
        if (compositing == ProGroupCompositing.PASS_THROUGH) {
            requirePsd(blendCode == "norm" && !hasMask,
                "PSD group $name needs a Normal layer record and no mask for Pass Through compositing.", id)
        }
        return Record(id, name, left, top, size, channels, opacity, flags and LAYER_HIDDEN == 0, blend, protection, nativeId,
            notes, userMask, section, clipping == 1, blendClipsAsGroup, folderMask, compositing)
    }

    private fun readSection(tag: ProPsdInput, name: String, id: Int?): SectionDivider {
        val type = tag.i32()
        requirePsd(type in 0..GROUP_BOUNDARY, "Layer $name belongs to an unsupported PSD group.", id)
        if (type == 0) requirePsd(tag.remaining == 0, "Layer $name has unsupported PSD section metadata.", id)
        if (tag.remaining == 0) return SectionDivider(type, ProGroupCompositing.ISOLATED)
        requirePsd(tag.remaining in setOf(8, 12) && tag.code() == "8BIM",
            "PSD group $name uses unsupported compositing.", id)
        val compositing = when (tag.code()) {
            "norm" -> ProGroupCompositing.ISOLATED
            "pass" -> {
                requirePsd(type == GROUP_OPEN || type == GROUP_CLOSED,
                    "PSD group boundary $name uses unsupported compositing.", id)
                ProGroupCompositing.PASS_THROUGH
            }
            else -> throw ProPsdRejected("PSD group $name uses unsupported compositing.", id)
        }
        if (tag.remaining != 0) requirePsd(tag.i32() == 0, "PSD group $name has an unsupported subtype.", id)
        return SectionDivider(type, compositing)
    }

    private fun readUserMask(
        input: ProPsdInput, name: String, id: Int?,
        left: Int, top: Int, right: Int, bottom: Int, size: ProPixelSize, canvas: ProPixelSize
    ): LayerMaskHeader {
        requirePsd(input.remaining == 20 && ProImportedPixelMask.supports(size),
            "Layer $name uses an unsupported or oversized pixel mask.", id)
        val maskTop = input.i32()
        val maskLeft = input.i32()
        val maskBottom = input.i32()
        val maskRight = input.i32()
        val sameBounds = maskTop == top && maskLeft == left && maskBottom == bottom && maskRight == right
        requirePsd(sameBounds || (left >= 0 && top >= 0 && right <= canvas.width && bottom <= canvas.height &&
            maskLeft >= left && maskTop >= top && maskRight <= right && maskBottom <= bottom &&
            maskLeft < maskRight && maskTop < maskBottom),
            "Layer $name needs its independent pixel mask bounds inside an on-canvas source layer.", id)
        val outside = input.u8()
        val flags = input.u8()
        val supportedFlags = flags == 0 || flags == USER_MASK_DISABLED ||
            flags == USER_MASK_PARAMETERS || flags == (USER_MASK_PARAMETERS or USER_MASK_DISABLED)
        requirePsd((outside == 0 || outside == 255) && supportedFlags,
            "Layer $name has unsupported positioning or blending flags on its pixel mask.", id)
        val density = if (flags and USER_MASK_PARAMETERS != 0) {
            requirePsd(input.u8() == USER_MASK_DENSITY,
                "Layer $name has unsupported pixel mask parameters.", id)
            input.u8()
        } else {
            input.zeroPadding(2, "user mask")
            255
        }
        return LayerMaskHeader(maskLeft - left, maskTop - top,
            if (sameBounds) size else ProPixelSize(maskRight - maskLeft, maskBottom - maskTop),
            UserMaskHeader(outside, flags and USER_MASK_DISABLED == 0, density))
    }

    private fun layerMask(
        leaf: ProPixelSize, header: LayerMaskHeader, samples: ByteArray, checkActive: () -> Unit
    ): ProPsdUserMask {
        val outside = header.mask.outside
        val full = if (header.size == leaf) samples else {
            ByteArray(leaf.pixelCount.toInt()) { outside.toByte() }.also { expanded ->
                repeat(header.size.height) { row ->
                    checkActive()
                    val first = row * header.size.width
                    samples.copyInto(expanded, (header.offsetY + row) * leaf.width + header.offsetX,
                        first, first + header.size.width)
                }
            }
        }
        return ProPsdUserMask(ProImportedPixelMask(leaf, outside, full), header.mask.enabled, header.mask.density)
    }

    private fun readFolderMask(input: ProPsdInput, name: String, id: Int?, canvas: ProPixelSize): FolderMaskHeader {
        requirePsd(input.remaining == 20, "PSD folder $name has unsupported group mask metadata.", id)
        val top = input.i32()
        val left = input.i32()
        val bottom = input.i32()
        val right = input.i32()
        requirePsd(left >= 0 && top >= 0 && right > left && bottom > top &&
            right <= canvas.width && bottom <= canvas.height,
            "PSD folder $name needs absolute group mask bounds inside the canvas.", id)
        val size = ProPixelSize(right - left, bottom - top)
        requirePsd(ProImportedPixelMask.supports(size), "PSD folder $name has an oversized group mask.", id)
        val outside = input.u8()
        val flags = input.u8()
        val supportedFlags = flags == 0 || flags == USER_MASK_DISABLED ||
            flags == USER_MASK_PARAMETERS || flags == (USER_MASK_PARAMETERS or USER_MASK_DISABLED)
        requirePsd((outside == 0 || outside == 255) && supportedFlags,
            "PSD folder $name has unsupported group mask positioning or blending flags.", id)
        val density = if (flags and USER_MASK_PARAMETERS != 0) {
            requirePsd(input.u8() == USER_MASK_DENSITY, "PSD folder $name has unsupported group mask parameters.", id)
            input.u8()
        } else {
            input.zeroPadding(2, "group user mask")
            255
        }
        return FolderMaskHeader(left, top, size, UserMaskHeader(outside, flags and USER_MASK_DISABLED == 0, density))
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

    private data class WriteRecord(
        val header: ByteArray, val layer: ProPsdLayer? = null, val folderMask: ProPsdFolderMask? = null
    )

    fun write(project: ProPsdDocument, output: OutputStream, checkActive: () -> Unit = {}) {
        project.validateClipping(checkActive)
        val records = ArrayList<WriteRecord>()
        fun writeNodes(nodes: List<ProPsdNode>) {
            for (node in nodes) {
                checkActive()
                when (node) {
                    is ProPsdLayer -> records += WriteRecord(encoded { writeRecord(node) }, node)
                    is ProPsdFolder -> {
                        records += WriteRecord(encoded { writeFolder(null) })
                        writeNodes(node.children)
                        records += WriteRecord(encoded { writeFolder(node) }, folderMask = node.userMask)
                    }
                }
            }
        }
        writeNodes(project.roots)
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
        val layerBytes = 2L + records.sumOf { entry ->
            val layer = entry.layer
            entry.header.size.toLong() + if (layer == null) {
                ProPsdPixels.rgbaIds.size * 2L + (entry.folderMask?.let { it.size.pixelCount + 2 } ?: 0L)
            } else {
                layer.pixels.byteCount + (layer.userMask?.plane?.size?.pixelCount ?: 0L) + layerChannelIds(layer).size * 2L
            }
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
        data.writeShort(if (project.composite.hasAlpha) -records.size else records.size)
        records.forEach { data.write(it.header) }
        for (entry in records) {
            checkActive()
            val layer = entry.layer
            if (layer == null) {
                repeat(ProPsdPixels.rgbaIds.size) { data.writeShort(0) }
                entry.folderMask?.let { mask ->
                    data.writeShort(0)
                    val raster = mask.raster
                    val width = mask.size.width
                    if (raster != null) {
                        val bytes = raster.copySamples()
                        repeat(mask.size.height) { row ->
                            checkActive()
                            data.write(bytes, row * width, width)
                        }
                    } else {
                        val sample = requireNotNull(mask.sample).toByte()
                        val row = ByteArray(width) { sample }
                        repeat(mask.size.height) {
                            checkActive()
                            data.write(row)
                        }
                    }
                }
                continue
            }
            for (channel in layerChannelIds(layer)) {
                checkActive()
                data.writeShort(0)
                if (channel == USER_MASK_CHANNEL) data.write(requireNotNull(layer.userMask).plane.copySamples())
                else layer.pixels.writePlane(channel, data, checkActive)
            }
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
        writeByte(if (layer.clippingBase == null) 0 else 1)
        writeByte(8 or (if (layer.visible) 0 else LAYER_HIDDEN) or (layer.protection and 1))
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
                val maskFlags = if (userMask.enabled) 0 else USER_MASK_DISABLED
                if (userMask.density == 255) {
                    writeByte(maskFlags)
                    writeShort(0)
                } else {
                    writeByte(maskFlags or USER_MASK_PARAMETERS)
                    writeByte(USER_MASK_DENSITY)
                    writeByte(userMask.density)
                }
            }
            writeInt(0)
            writePascal(layer.name.map { if (it.code in 32..126) it else '?' }.joinToString("").toByteArray(Charsets.US_ASCII), 4)
            writeTag("luni", encoded {
                writeInt(layer.name.length)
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

    private fun DataOutputStream.writeFolder(folder: ProPsdFolder?) {
        repeat(4) { writeInt(0) }
        val mask = folder?.userMask
        writeShort(ProPsdPixels.rgbaIds.size + if (mask == null) 0 else 1)
        for (channel in ProPsdPixels.rgbaIds) {
            writeShort(channel)
            writeInt(2)
        }
        if (mask != null) {
            writeShort(USER_MASK_CHANNEL)
            writeInt(mask.size.pixelCount.toInt() + 2)
        }
        writeBytes("8BIM")
        writeBytes("norm")
        writeByte(folder?.opacity ?: 255)
        writeByte(0)
        writeByte(0x18 or (if (folder?.visible != true) LAYER_HIDDEN else 0))
        writeByte(0)
        val extra = encoded {
            if (mask == null) writeInt(0) else {
                writeInt(20)
                writeInt(mask.top)
                writeInt(mask.left)
                writeInt(mask.bottom)
                writeInt(mask.right)
                writeByte(mask.outside)
                val flags = if (mask.enabled) 0 else USER_MASK_DISABLED
                if (mask.density == 255) {
                    writeByte(flags)
                    writeShort(0)
                } else {
                    writeByte(flags or USER_MASK_PARAMETERS)
                    writeByte(USER_MASK_DENSITY)
                    writeByte(mask.density)
                }
            }
            writeInt(0)
            val name = folder?.name ?: "</Layer group>"
            writePascal(name.map { if (it.code in 32..126) it else '?' }.joinToString("").toByteArray(Charsets.US_ASCII), 4)
            writeTag("luni", encoded {
                writeInt(name.length)
                write(name.toByteArray(Charsets.UTF_16BE))
                writeShort(0)
            })
            folder?.let {
                writeTag("lyid", encoded { writeInt(it.id) })
                it.nativeId?.let { id -> writeTag("GZid", id.toByteArray(Charsets.US_ASCII)) }
            }
            writeTag("lsct", encoded {
                writeInt(when {
                    folder == null -> GROUP_BOUNDARY
                    folder.expanded -> GROUP_OPEN
                    else -> GROUP_CLOSED
                })
                writeBytes("8BIM")
                writeBytes(if (folder?.compositing == ProGroupCompositing.PASS_THROUGH) "pass" else "norm")
            })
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
