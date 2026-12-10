package com.greenezone.gzphotoeditor.editor

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** Read supported IPTC IIM fields from an original JPEG or a verified TIFF packet. */
internal object RegularJpegIptc {
    private const val APP13 = 0xed
    private const val IPTC_RESOURCE = 0x0404
    private const val RESOURCE_SIGNATURE = 0x3842494d // 8BIM
    private const val DATASET_MARKER = 0x1c
    private const val CHARACTER_SET = 0x015a
    private const val OBJECT_NAME = 0x0205
    private const val MAX_OBJECT_NAME_BYTES = 64
    private const val KEYWORD = 0x0219
    private const val MAX_KEYWORD_BYTES = 64
    const val MAX_PACKET_BYTES = 65_533
    private const val BY_LINE = 0x0250
    private const val HEADLINE = 0x0269
    private const val CREDIT = 0x026e
    private const val COPYRIGHT = 0x0274
    private const val CAPTION = 0x0278
    private val photoshop = "Photoshop 3.0\u0000".toByteArray(Charsets.US_ASCII)
    private val utf8Designation = byteArrayOf(0x1b, 0x25, 0x47)

    class Malformed(message: String, cause: Throwable? = null) : IOException(message, cause)

    data class Inspection(val patch: RegularCatalogXmp.Patch?, val keywordsUnavailable: Boolean = false)

    fun read(source: InputStream, checkActive: () -> Unit = {}): Inspection {
        val input = DataInputStream(source.buffered())
        checkActive()
        input.mark(2)
        if (input.readUnsignedShort() != 0xffd8) {
            throw Malformed("IPTC import requires a JPEG original.")
        }
        input.reset()

        var packet: ByteArray? = null
        RegularJpegXmp.walkHeader(input, checkActive) { marker, _, size, bytes ->
            if (marker == APP13 && size >= photoshop.size && photoshop.indices.all { bytes[it] == photoshop[it] }) {
                val resources = ByteBuffer.wrap(bytes, 0, size)
                resources.position(photoshop.size)
                while (resources.hasRemaining()) {
                    checkActive()
                    if (resources.remaining() < 7 || resources.int != RESOURCE_SIGNATURE) invalidResource()
                    val id = resources.short.toInt() and 0xffff
                    val nameBytes = resources.unsignedByte()
                    val nameTail = nameBytes + if (nameBytes % 2 == 0) 1 else 0
                    if (resources.remaining() < nameTail + Int.SIZE_BYTES) invalidResource()
                    resources.position(resources.position() + nameTail)
                    val length = resources.int
                    if (length < 0 || length > resources.remaining() ||
                        length % 2 > resources.remaining() - length) invalidResource()
                    if (id == IPTC_RESOURCE) {
                        if (packet != null) throw Malformed("The JPEG contains more than one IPTC resource.")
                        packet = ByteArray(length).also { resources.get(it) }
                    } else resources.position(resources.position() + length)
                    if (length % 2 == 1) resources.get()
                }
            }
        }
        return packet?.let { readDatasets(it, checkActive) } ?: Inspection(null)
    }

    fun readDatasets(packet: ByteArray, checkActive: () -> Unit): Inspection =
        readDatasets(packet, allowTrailingPadding = false, checkActive = checkActive)

    fun readDatasets(packet: ByteArray, allowTrailingPadding: Boolean, checkActive: () -> Unit): Inspection {
        if (packet.size > MAX_PACKET_BYTES) throw Malformed("The IPTC packet exceeds the supported size.")
        val fields = mutableMapOf<Int, ByteArray>()
        val keywords = mutableListOf<ByteArray>()
        val byLines = mutableListOf<ByteArray>()
        var keywordsUnavailable = false
        val input = ByteBuffer.wrap(packet)
        while (input.hasRemaining()) {
            checkActive()
            if (allowTrailingPadding && input.remaining() <= 3 &&
                (input.position() until input.limit()).all { input.get(it) == 0.toByte() }) break
            if (input.remaining() < 5 || input.unsignedByte() != DATASET_MARKER) invalidDataset()
            val dataset = input.short.toInt() and 0xffff
            val length = datasetLength(input)
            if (dataset == KEYWORD) {
                if (!keywordsUnavailable && length in 1..MAX_KEYWORD_BYTES &&
                    keywords.size < RegularCatalog.MAX_TAGS_PER_ITEM) {
                    keywords += ByteArray(length).also { input.get(it) }
                } else {
                    keywordsUnavailable = true
                    input.position(input.position() + length)
                }
                continue
            }
            if (dataset == BY_LINE) {
                if (length !in 1..32 || byLines.size >= RegularCatalog.MAX_CREATORS_PER_ITEM) invalidDataset()
                byLines += ByteArray(length).also { input.get(it) }
                continue
            }
            val maximum = when (dataset) {
                CHARACTER_SET, CREDIT -> 32
                OBJECT_NAME -> MAX_OBJECT_NAME_BYTES
                COPYRIGHT -> 128
                HEADLINE -> RegularCatalog.MAX_HEADLINE_BYTES
                CAPTION -> 2_000
                else -> null
            }
            if (maximum == null) {
                input.position(input.position() + length)
            } else {
                if (length > maximum) invalidDataset()
                if (dataset in fields) throw Malformed("The original contains repeated IPTC metadata fields.")
                fields[dataset] = ByteArray(length).also { input.get(it) }
            }
        }

        val encoding = fields[CHARACTER_SET]
        val charset = when {
            encoding == null -> Charsets.US_ASCII
            encoding.contentEquals(utf8Designation) -> Charsets.UTF_8
            else -> throw Malformed("The original declares an unsupported IPTC character encoding.")
        }
        fun decode(bytes: ByteArray): String = try {
            charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (invalid: CharacterCodingException) {
            throw Malformed("The IPTC text does not match its character encoding.", invalid)
        }

        val title = fields[OBJECT_NAME]?.let {
            val name = decode(it)
            if (name.any { it.isISOControl() || it == '\uFFFE' || it == '\uFFFF' }) {
                throw Malformed("The IPTC title is invalid.")
            }
            name.trim().takeIf(String::isNotEmpty)
        }
        val caption = fields[CAPTION]?.let {
            RegularCatalog.normalizeDescription(decode(it)) ?: throw Malformed("The IPTC caption is invalid.")
        }
        val credit = fields[CREDIT]?.let {
            RegularCatalog.normalizeCreditLine(decode(it)) ?: throw Malformed("The IPTC credit line is invalid.")
        }
        val headline = fields[HEADLINE]?.let {
            RegularCatalog.normalizeHeadline(decode(it)) ?: throw Malformed("The IPTC headline is invalid.")
        }
        val copyright = fields[COPYRIGHT]?.let {
            val notice = decode(it)
            if (notice.any { it.isISOControl() }) throw Malformed("The IPTC copyright notice is invalid.")
            RegularCatalog.normalizeCopyrightNotice(notice) ?: throw Malformed("The IPTC copyright notice is invalid.")
        }
        val creators = byLines.takeIf { it.isNotEmpty() }?.let {
            RegularCatalog.normalizeCreators(it.map(::decode)) ?: throw Malformed("The IPTC by-line is invalid.")
        }
        val tags = if (keywordsUnavailable || keywords.isEmpty()) null else try {
            val decoded = keywords.mapTo(LinkedHashSet(), ::decode)
            if (decoded.any { text -> text.any { it.isISOControl() || it == '\uFFFE' || it == '\uFFFF' } }) null
            else RegularCatalog.normalizeTags(decoded)
        } catch (_: Malformed) {
            null
        }
        val patch = if (title == null && caption == null && credit == null && headline == null &&
            tags == null && copyright == null && creators == null) null
        else RegularCatalogXmp.Patch(name = title, rating = null, tags = tags,
            description = caption, creditLine = credit, copyrightNotice = copyright, creators = creators,
            headline = headline)
        return Inspection(patch, keywordsUnavailable || (keywords.isNotEmpty() && tags == null))
    }

    private fun datasetLength(input: ByteBuffer): Int {
        val word = input.short.toInt() and 0xffff
        val length = if (word <= 0x7fff) word.toLong() else {
            val octets = word and 0x7fff
            if (octets !in 1..4 || octets > input.remaining()) invalidDataset()
            var extended = 0L
            repeat(octets) { extended = (extended shl 8) or input.unsignedByte().toLong() }
            if (extended <= 0x7fff) invalidDataset()
            extended
        }
        if (length > input.remaining()) invalidDataset()
        return length.toInt()
    }

    private fun ByteBuffer.unsignedByte() = get().toInt() and 0xff

    private fun invalidResource(): Nothing = throw Malformed("The Photoshop JPEG resource block is malformed.")

    private fun invalidDataset(): Nothing = throw Malformed("The original contains an invalid IPTC dataset.")
}
