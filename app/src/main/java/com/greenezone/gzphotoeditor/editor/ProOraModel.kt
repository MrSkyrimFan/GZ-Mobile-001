package com.greenezone.gzphotoeditor.editor

import java.io.IOException
import java.io.OutputStream
import java.util.Collections

/** The raster baseline subset. Internal node order follows Pro's bottom-to-top paint order. */
internal sealed interface ProOraNode {
    val id: String
    val name: String
    val opacity: Float
    val visible: Boolean
    val blend: ProBlend
    val locked: Boolean
    val metadata: List<ProOraAttribute>

    data class Layer(
        override val id: String,
        override val name: String,
        val source: String,
        val x: Int = 0,
        val y: Int = 0,
        override val opacity: Float = 1f,
        override val visible: Boolean = true,
        override val blend: ProBlend = ProBlend.NORMAL,
        override val locked: Boolean = false,
        val selected: Boolean = false,
        val canvasBackground: ProBackground? = null,
        override val metadata: List<ProOraAttribute> = emptyList()
    ) : ProOraNode

    data class Group(
        override val id: String,
        override val name: String,
        val children: List<ProOraNode>,
        override val opacity: Float = 1f,
        override val visible: Boolean = true,
        override val blend: ProBlend = ProBlend.NORMAL,
        override val locked: Boolean = false,
        val isolated: Boolean = true,
        override val metadata: List<ProOraAttribute> = emptyList(),
        val fractionalOpacityRoundedToOne: String? = null
    ) : ProOraNode {
        val hasFractionalOpacity: Boolean
            get() = opacity < 1f || fractionalOpacityRoundedToOne != null
    }
}

internal data class ProOraAttribute(val namespace: String, val name: String, val value: String)

internal data class ProOraRecordNote(
    val recordId: String?,
    val recordName: String,
    val detail: String,
    val requiresImportConfirmation: Boolean = false
)

internal class ProOraRejected(message: String, val recordId: String? = null) : IOException(message)

internal class ProOraPng internal constructor(
    val size: ProPixelSize,
    val interlaced: Boolean,
    val bitDepth: Int,
    val hasExternalColor: Boolean,
    val hasEncodedOrientation: Boolean,
    private val encoded: ByteArray
) {
    val byteCount: Int get() = encoded.size
    fun copyBytes(): ByteArray = encoded.copyOf()
    internal fun writeTo(output: OutputStream) = output.write(encoded)
    internal fun updateCrc(crc: java.util.zip.CRC32) = crc.update(encoded)
}

internal class ProOraOpaqueFile internal constructor(private val data: ByteArray) {
    val byteCount: Int get() = data.size
    fun copyBytes(): ByteArray = data.copyOf()
    internal fun writeTo(output: OutputStream) = output.write(data)
    internal fun updateCrc(crc: java.util.zip.CRC32) = crc.update(data)
}

internal class ProOraPackage(
    val name: String,
    val size: ProPixelSize,
    roots: List<ProOraNode>,
    images: Map<String, ProOraPng>,
    val merged: ProOraPng,
    val thumbnail: ProOraPng,
    val xResolution: Int? = null,
    val yResolution: Int? = null,
    metadata: List<ProOraAttribute> = emptyList(),
    opaqueFiles: Map<String, ProOraOpaqueFile> = emptyMap(),
    notes: List<ProOraRecordNote> = emptyList(),
    val version: String = ProOraLimits.VERSION
) {
    val roots: List<ProOraNode> = freezeNodes(roots)
    val images: Map<String, ProOraPng> = Collections.unmodifiableMap(LinkedHashMap(images))
    val metadata: List<ProOraAttribute> = Collections.unmodifiableList(ArrayList(metadata))
    val opaqueFiles: Map<String, ProOraOpaqueFile> = Collections.unmodifiableMap(LinkedHashMap(opaqueFiles))
    val notes: List<ProOraRecordNote> = Collections.unmodifiableList(ArrayList(notes))

    private fun freezeNodes(input: List<ProOraNode>, depth: Int = 0): List<ProOraNode> =
        Collections.unmodifiableList(input.map {
            val fields = Collections.unmodifiableList(ArrayList(it.metadata))
            when (it) {
                is ProOraNode.Layer -> it.copy(metadata = fields)
                is ProOraNode.Group -> {
                    rejectUnless(depth < ProOraLimits.MAX_DEPTH, "The OpenRaster group tree exceeds its depth.")
                    it.copy(children = freezeNodes(it.children, depth + 1), metadata = fields)
                }
            }
        })
}

internal object ProOraLimits {
    const val MAX_ARCHIVE_BYTES = 32L * 1024 * 1024
    const val MAX_ENTRY_BYTES = 16 * 1024 * 1024
    const val MAX_XML_BYTES = 256 * 1024
    const val MAX_OPAQUE_BYTES = 256 * 1024
    const val MAX_ENTRIES = 64
    const val MAX_LAYERS = ProMath.MAX_LAYERS + 1
    const val MAX_GROUPS = ProLayerTree.MAX_GROUPS
    const val MAX_DEPTH = ProLayerTree.MAX_GROUP_DEPTH
    const val MAX_EDGE = 4096
    const val MAX_IMAGE_PIXELS = 4_194_304L
    const val MAX_RASTER_PIXELS = 18_874_368L
    const val MAX_OFFSET = 32_768
    const val MAX_NAME = 512
    const val MAX_ATTRIBUTES = 12
    const val MAX_NOTE_VALUE = 1024
    const val EXTENSION = "urn:greenezone:openraster:1"
    const val VERSION = "0.0.6"
    const val MIME = "image/openraster"
    const val MIME_PATH = "mimetype"
    const val STACK_PATH = "stack.xml"
    const val MERGED_PATH = "mergedimage.png"
    const val PREVIEW_PATH = "Thumbnails/thumbnail.png"

    private val safePath = Regex("[A-Za-z0-9_./ -]{1,160}")
    val xmlName = Regex("[A-Za-z_][A-Za-z0-9_.-]{0,63}")

    fun supports(size: ProPixelSize) = size.edge <= MAX_EDGE && size.pixelCount <= MAX_IMAGE_PIXELS

    fun safePath(value: String): Boolean = safePath.matches(value) &&
        value.split('/').all { it.isNotEmpty() && it != "." && it != ".." }

    fun text(value: String, max: Int): Boolean = value.length <= max &&
        value.codePoints().allMatch { it in 0x20..0xD7FF || it in 0xE000..0xFFFD || it in 0x10000..0x10FFFF }

    val blends: Map<String, ProBlend> = linkedMapOf(
        "svg:src-over" to ProBlend.NORMAL, "svg:multiply" to ProBlend.MULTIPLY,
        "svg:screen" to ProBlend.SCREEN, "svg:overlay" to ProBlend.OVERLAY, "svg:darken" to ProBlend.DARKEN,
        "svg:lighten" to ProBlend.LIGHTEN, "svg:color-dodge" to ProBlend.COLOR_DODGE,
        "svg:color-burn" to ProBlend.COLOR_BURN, "svg:hard-light" to ProBlend.HARD_LIGHT,
        "svg:soft-light" to ProBlend.SOFT_LIGHT, "svg:difference" to ProBlend.DIFFERENCE,
        "svg:hue" to ProBlend.HUE, "svg:saturation" to ProBlend.SATURATION, "svg:color" to ProBlend.COLOR,
        "svg:luminosity" to ProBlend.LUMINOSITY
    )

    fun blend(blend: ProBlend, id: String? = null): String = blends.entries.firstOrNull { it.value == blend }?.key
        ?: throw ProOraRejected("The blend mode ${blend.label} is outside the declared OpenRaster subset.", id)
}
