package com.greenezone.gzphotoeditor.editor

import java.io.IOException
import java.io.OutputStream
import java.util.Collections
import kotlin.math.min

internal class ProPsdRejected(message: String, val layerId: Int? = null) : IOException(message)

/** PSD channels are straight eight-bit samples, including RGB beneath fully transparent pixels. */
internal class ProPsdPixels private constructor(
    val size: ProPixelSize,
    private val channels: Map<Int, ByteArray>
) {
    val hasAlpha: Boolean get() = ALPHA in channels
    val byteCount: Long get() = size.pixelCount * channels.size

    fun copyPlane(channel: Int): ByteArray? = channels[channel]?.copyOf()

    fun hasBinaryAlpha(checkActive: () -> Unit): Boolean {
        val alpha = channels[ALPHA] ?: return true
        for (index in alpha.indices) {
            if ((index and 4095) == 0) checkActive()
            if (alpha[index] != 0.toByte() && alpha[index] != (-1).toByte()) return false
        }
        return true
    }

    fun copyArgbRow(y: Int, destination: IntArray) {
        require(y in 0 until size.height && destination.size >= size.width)
        val r = channels.getValue(RED)
        val g = channels.getValue(GREEN)
        val b = channels.getValue(BLUE)
        val a = channels[ALPHA]
        val offset = y * size.width
        for (x in 0 until size.width) {
            val index = offset + x
            destination[x] = ((a?.get(index)?.toInt()?.and(255) ?: 255) shl 24) or
                ((r[index].toInt() and 255) shl 16) or ((g[index].toInt() and 255) shl 8) or
                (b[index].toInt() and 255)
        }
    }

    fun writePlane(channel: Int, output: OutputStream, checkActive: () -> Unit) {
        val bytes = channels.getValue(channel)
        var offset = 0
        while (offset < bytes.size) {
            checkActive()
            val count = min(64 * 1024, bytes.size - offset)
            output.write(bytes, offset, count)
            offset += count
        }
    }

    override fun equals(other: Any?): Boolean = other is ProPsdPixels && size == other.size &&
        channels.keys == other.channels.keys &&
        channels.all { (id, values) -> values.contentEquals(other.channels.getValue(id)) }

    override fun hashCode(): Int = 31 * size.hashCode() + channels.entries.sumOf { (id, values) ->
        31 * id.hashCode() + values.contentHashCode()
    }

    companion object {
        const val RED = 0
        const val GREEN = 1
        const val BLUE = 2
        const val ALPHA = -1
        val rgbIds = listOf(RED, GREEN, BLUE)
        val rgbaIds = rgbIds + ALPHA

        fun fromPlanes(size: ProPixelSize, values: Map<Int, ByteArray>): ProPsdPixels =
            takeOwned(size, values.mapValues { it.value.copyOf() })

        /** Transfer fresh arrays from the codec or bounded raster bridge. */
        internal fun takeOwned(size: ProPixelSize, values: Map<Int, ByteArray>): ProPsdPixels {
            require(ProPsdLimits.supports(size))
            require(values.keys == rgbIds.toSet() || values.keys == rgbaIds.toSet())
            require(values.values.all { it.size.toLong() == size.pixelCount })
            return ProPsdPixels(size, Collections.unmodifiableMap(LinkedHashMap(values)))
        }

        fun fromArgbRows(
            size: ProPixelSize, hasAlpha: Boolean, checkActive: () -> Unit,
            fill: (Int, IntArray) -> Unit
        ): ProPsdPixels {
            require(ProPsdLimits.supports(size))
            val channels = (if (hasAlpha) rgbaIds else rgbIds).associateWith { ByteArray(size.pixelCount.toInt()) }
            val red = channels.getValue(RED)
            val green = channels.getValue(GREEN)
            val blue = channels.getValue(BLUE)
            val alpha = channels[ALPHA]
            val row = IntArray(size.width)
            for (y in 0 until size.height) {
                checkActive()
                fill(y, row)
                for (x in row.indices) {
                    val pixel = row[x]
                    val index = y * size.width + x
                    red[index] = (pixel ushr 16).toByte()
                    green[index] = (pixel ushr 8).toByte()
                    blue[index] = pixel.toByte()
                    alpha?.set(index, (pixel ushr 24).toByte())
                }
            }
            return takeOwned(size, channels)
        }
    }
}

internal data class ProPsdUserMask(val plane: ProImportedPixelMask, val enabled: Boolean)

/** A standard user mask with independent absolute pixel bounds on an isolated folder. */
internal data class ProPsdFolderMask(
    val left: Int, val top: Int, val right: Int, val bottom: Int,
    val outside: Int, val sample: Int?, val enabled: Boolean,
    val raster: ProImportedPixelMask? = null
) {
    val size: ProPixelSize

    init {
        require(left >= 0 && top >= 0 && left < right && top < bottom)
        size = ProPixelSize(right - left, bottom - top)
        require(ProImportedPixelMask.supports(size) && (outside == 0 || outside == 255))
        require(if (raster == null) sample != null && supportsCoverage(outside, sample)
            else sample == null && raster.size == size && raster.outside == outside)
    }

    fun fits(canvas: ProPixelSize): Boolean = right <= canvas.width && bottom <= canvas.height

    companion object {
        fun supportsCoverage(outside: Int, sample: Int): Boolean =
            (outside == 0 && sample == 255) || (outside == 255 && sample in 0..254)
    }
}

internal sealed interface ProPsdNode {
    val id: Int
    val name: String
    val nativeId: String?
}

internal data class ProPsdLayer(
    override val id: Int,
    override val name: String,
    val x: Int,
    val y: Int,
    val pixels: ProPsdPixels,
    val opacity: Int = 255,
    val visible: Boolean = true,
    val blend: ProBlend = ProBlend.NORMAL,
    val protection: Int = 0,
    override val nativeId: String? = null,
    val userMask: ProPsdUserMask? = null,
    val clippingBase: Int? = null
) : ProPsdNode {
    init {
        require(id > 0 && opacity in 0..255 && protection in 0..7)
        require(ProPsdLimits.validName(name) && x in -ProPsdLimits.MAX_OFFSET..ProPsdLimits.MAX_OFFSET &&
            y in -ProPsdLimits.MAX_OFFSET..ProPsdLimits.MAX_OFFSET)
        require(nativeId == null || ProMath.validId(nativeId))
        require(userMask == null || userMask.plane.size == pixels.size)
        require(clippingBase == null || clippingBase > 0 && clippingBase != id)
    }
}

internal class ProPsdFolder(
    override val id: Int,
    override val name: String,
    children: List<ProPsdNode>,
    override val nativeId: String? = null,
    val expanded: Boolean = true,
    val opacity: Int = 255,
    val visible: Boolean = true,
    val userMask: ProPsdFolderMask? = null,
    val compositing: ProGroupCompositing = ProGroupCompositing.ISOLATED
) : ProPsdNode {
    val children: List<ProPsdNode> = Collections.unmodifiableList(ArrayList(children))

    init {
        require(id > 0 && ProPsdLimits.validName(name) && children.isNotEmpty() && opacity in 0..255)
        require(compositing != ProGroupCompositing.PASS_THROUGH || (opacity == 255 && userMask == null))
        require(nativeId == null || ProMath.validId(nativeId))
    }

    override fun equals(other: Any?): Boolean =
        other is ProPsdFolder && id == other.id && name == other.name && nativeId == other.nativeId &&
            expanded == other.expanded && opacity == other.opacity && visible == other.visible &&
            children == other.children && userMask == other.userMask && compositing == other.compositing

    override fun hashCode(): Int =
        listOf(id, name, nativeId, expanded, opacity, visible, children, userMask, compositing).hashCode()
}

/** Safe document metadata is preserved verbatim for PSD-to-PSD round trips. */
internal class ProPsdImageResource(val id: Int, name: ByteArray, data: ByteArray) {
    private val rawName = name.copyOf()
    private val payload = data.copyOf()

    init {
        require(id in 0..65535 && name.size <= 255 && data.size <= ProPsdLimits.MAX_RESOURCE_BYTES)
    }

    val byteCount: Int get() = payload.size
    fun nameBytes(): ByteArray = rawName.copyOf()
    fun dataBytes(): ByteArray = payload.copyOf()

    override fun equals(other: Any?): Boolean = other is ProPsdImageResource && id == other.id &&
        rawName.contentEquals(other.rawName) && payload.contentEquals(other.payload)

    override fun hashCode(): Int = 31 * (31 * id + rawName.contentHashCode()) + payload.contentHashCode()
}

internal data class ProPsdNote(val recordName: String, val detail: String, val layerId: Int? = null)

/** The editor and PSD file both store layers in bottom-to-top paint order. */
internal class ProPsdDocument(
    val size: ProPixelSize,
    layers: List<ProPsdLayer>,
    val composite: ProPsdPixels,
    selectedIds: List<Int> = emptyList(),
    resources: List<ProPsdImageResource> = emptyList(),
    notes: List<ProPsdNote> = emptyList(),
    roots: List<ProPsdNode> = layers
) {
    val layers: List<ProPsdLayer> = Collections.unmodifiableList(ArrayList(layers))
    val roots: List<ProPsdNode> = Collections.unmodifiableList(ArrayList(roots))
    val selectedIds: List<Int> = Collections.unmodifiableList(ArrayList(selectedIds))
    val resources: List<ProPsdImageResource> = Collections.unmodifiableList(ArrayList(resources))
    val notes: List<ProPsdNote> = Collections.unmodifiableList(ArrayList(notes))

    init {
        require(ProPsdLimits.supports(size) && composite.size == size)
        require(layers.size in 1..ProPsdLimits.MAX_LAYERS)
        val ids = layers.map { it.id }.toSet()
        require(ids.size == layers.size && selectedIds.size == selectedIds.toSet().size && ids.containsAll(selectedIds))
        val used = mutableSetOf<Int>()
        val nativeIds = mutableSetOf<String>()
        val orderedLeaves = mutableListOf<ProPsdLayer>()
        var folderMaskSamples = 0L
        var groups = 0
        fun visit(nodes: List<ProPsdNode>, depth: Int) {
            require(nodes.size <= ProPsdLimits.MAX_LAYERS + ProLayerTree.MAX_GROUPS)
            var base: ProPsdLayer? = null
            for (node in nodes) {
                require(used.add(node.id) && (node.nativeId == null || nativeIds.add(requireNotNull(node.nativeId))))
                when (node) {
                    is ProPsdLayer -> {
                        require(orderedLeaves.size < ProPsdLimits.MAX_LAYERS)
                        if (node.clippingBase == null) base = node
                        else requirePsd(base?.id == node.clippingBase,
                            "Layer ${node.name} needs an adjacent raster clipping base in the same folder.", node.id)
                        orderedLeaves += node
                    }
                    is ProPsdFolder -> {
                        base = null
                        require(++groups <= ProLayerTree.MAX_GROUPS && depth < ProLayerTree.MAX_GROUP_DEPTH)
                        node.userMask?.let { mask ->
                            requirePsd(mask.fits(size), "PSD folder ${node.name} has a mask outside the canvas.", node.id)
                            folderMaskSamples += mask.size.pixelCount
                        }
                        visit(node.children, depth + 1)
                    }
                }
            }
        }
        visit(this.roots, 0)
        require(orderedLeaves == this.layers)
        val masks = folderMaskSamples + layers.sumOf { it.userMask?.plane?.size?.pixelCount ?: 0L }
        require(masks <= ProImportedPixelMask.MAX_DOCUMENT_SAMPLES)
        require(layers.sumOf { it.pixels.byteCount } + masks + composite.byteCount <= ProPsdLimits.MAX_DECODED_BYTES)
        require(resources.size <= ProPsdLimits.MAX_RESOURCES && resources.map { it.id }.distinct().size == resources.size &&
            resources.none { it.id == ProPsdLimits.SELECTION_RESOURCE } &&
            resources.sumOf { it.byteCount } + (if (selectedIds.isEmpty()) 0 else 2 + 4 * selectedIds.size) <=
                ProPsdLimits.MAX_RESOURCE_BYTES)
    }

    fun validateClipping(checkActive: () -> Unit) {
        val participants = layers.flatMap { layer ->
            layer.clippingBase?.let { listOf(layer.id, it) }.orEmpty()
        }.toSet()
        if (participants.isEmpty()) return
        val layersById = layers.associateBy(ProPsdLayer::id)
        val bases = layers.mapNotNull(ProPsdLayer::clippingBase).toSet()
        // Report an unsupported clipped record before checking its dependent base.
        for (id in participants) {
            checkActive()
            val layer = layersById.getValue(id)
            requirePsd(layer.visible && layer.blend == ProBlend.NORMAL,
                "Layer ${layer.name} needs visible Normal clipping.", layer.id)
            requirePsd(id !in bases || layer.userMask == null,
                "Layer ${layer.name} cannot keep a pixel mask on a raster clipping base.", layer.id)
            requirePsd(layer.x >= 0 && layer.y >= 0 &&
                layer.x + layer.pixels.size.width <= size.width && layer.y + layer.pixels.size.height <= size.height,
                "Layer ${layer.name} needs whole-pixel clipping placement inside the canvas.", layer.id)
            if (id in bases) {
                requirePsd(layer.opacity == 255, "Layer ${layer.name} needs full opacity as a raster clipping base.", layer.id)
                requirePsd(layer.pixels.hasBinaryAlpha(checkActive),
                    "Layer ${layer.name} has partial alpha as a clipping base.", layer.id)
            }
        }

        val canvasBytes = size.pixelCount * 4L
        // A native clipping run uses one full canvas for its base and one for
        // the current member. An editable member mask can add a layer surface.
        // Every enclosing isolated folder adds a canvas. Reserve the same
        // capacity for disabled masks and hidden or zero-opacity folders.
        fun validateScratch(nodes: List<ProPsdNode>, enclosingIsolatedFolders: Int) {
            for (node in nodes) {
                checkActive()
                when (node) {
                    is ProPsdLayer -> if (node.clippingBase != null) {
                        val memberPlanes = if (node.userMask == null) 2 else 3
                        requirePsd((enclosingIsolatedFolders + memberPlanes) * canvasBytes <=
                            ProPsdLimits.MAX_NATIVE_GROUP_SCRATCH_BYTES,
                            "Layer ${node.name} exceeds the native clipping scratch budget at this canvas size.", node.id)
                    }
                    is ProPsdFolder -> {
                        val isolated = enclosingIsolatedFolders + if (node.compositing == ProGroupCompositing.ISOLATED) 1 else 0
                        requirePsd(isolated * canvasBytes <= ProPsdLimits.MAX_NATIVE_GROUP_SCRATCH_BYTES,
                            "PSD folder ${node.name} exceeds the native group scratch budget at this canvas size.", node.id)
                        validateScratch(node.children, isolated)
                    }
                }
            }
        }
        validateScratch(roots, 0)
    }
}

internal object ProPsdLimits {
    const val MAX_FILE_BYTES = 32 * 1024 * 1024
    const val MAX_DECODED_BYTES = 32L * 1024 * 1024
    const val MAX_NATIVE_GROUP_SCRATCH_BYTES = 32L * 1024 * 1024
    const val MAX_RESOURCE_BYTES = 1024 * 1024
    const val MAX_RESOURCES = 80
    const val MAX_RECORD_EXTRA_BYTES = 64 * 1024
    const val MAX_NAME = 255
    const val MAX_EDGE = 4096
    const val MAX_PIXELS = 4_194_304L
    const val MAX_OFFSET = 32768
    const val MAX_LAYERS = ProMath.MAX_LAYERS + 1
    const val MAX_LAYER_RECORDS = MAX_LAYERS + ProLayerTree.MAX_GROUPS * 2
    const val SELECTION_RESOURCE = 1069
    const val ICC_RESOURCE = 1039
    const val ICC_UNTAGGED_RESOURCE = 1041

    fun supports(size: ProPixelSize): Boolean = size.width in 1..MAX_EDGE &&
        size.height in 1..MAX_EDGE && size.pixelCount <= MAX_PIXELS

    fun validName(value: String): Boolean = value.length in 1..MAX_NAME &&
        value.none { it.code < 32 || it.code == 127 } && Charsets.UTF_16BE.newEncoder().canEncode(value)

    val blendKeys = linkedMapOf(
        ProBlend.NORMAL to "norm", ProBlend.DARKEN to "dark", ProBlend.MULTIPLY to "mul ",
        ProBlend.COLOR_BURN to "idiv", ProBlend.LIGHTEN to "lite", ProBlend.SCREEN to "scrn",
        ProBlend.COLOR_DODGE to "div ", ProBlend.OVERLAY to "over", ProBlend.SOFT_LIGHT to "sLit",
        ProBlend.HARD_LIGHT to "hLit", ProBlend.DIFFERENCE to "diff", ProBlend.EXCLUSION to "smud",
        ProBlend.HUE to "hue ", ProBlend.SATURATION to "sat ", ProBlend.COLOR to "colr",
        ProBlend.LUMINOSITY to "lum "
    )
    val blends = blendKeys.entries.associate { (blend, key) -> key to blend }
}

internal fun requirePsd(valid: Boolean, message: String, layerId: Int? = null) {
    if (!valid) throw ProPsdRejected(message, layerId)
}
