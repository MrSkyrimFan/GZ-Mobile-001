package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import javax.xml.parsers.ParserConfigurationException
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

/** Reads and writes a bounded photo sidecar subset, including named Photoshop color labels. */
internal object RegularCatalogXmp {
    const val MAX_BYTES = 64 * 1024
    const val MIME = "application/rdf+xml"
    private const val MAX_ELEMENTS = 1_024
    private const val MAX_DEPTH = 24
    private const val MAX_ATTRIBUTES = 256
    private const val RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
    private const val DC = "http://purl.org/dc/elements/1.1/"
    private const val XMP = "http://ns.adobe.com/xap/1.0/"
    private const val XMP_RIGHTS = "http://ns.adobe.com/xap/1.0/rights/"
    private const val PHOTOSHOP = "http://ns.adobe.com/photoshop/1.0/"
    private const val META = "adobe:ns:meta/"
    private const val XML = "http://www.w3.org/XML/1998/namespace"

    private data class Name(val namespace: String, val local: String)
    private val rdfRoot = Name(RDF, "RDF")
    private val description = Name(RDF, "Description")
    private val about = Name(RDF, "about")
    private val item = Name(RDF, "li")
    private val rating = Name(XMP, "Rating")
    private val title = Name(DC, "title")
    private val caption = Name(DC, "description")
    private val copyright = Name(DC, "rights")
    private val creator = Name(DC, "creator")
    private val keywords = Name(DC, "subject")
    private val colorLabel = Name(PHOTOSHOP, "LabelColor")
    private val credit = Name(PHOTOSHOP, "Credit")
    private val headline = Name(PHOTOSHOP, "Headline")
    private val usageTerms = Name(XMP_RIGHTS, "UsageTerms")
    private val language = Name(XML, "lang")
    private val integralDecimal = Regex("[+]?[0-9]{1,12}(?:\\.0{1,12})?")

    data class Patch(
        val name: String?, val rating: Int?, val tags: Set<String>?, val color: RegularCatalog.ColorLabel? = null,
        val description: String? = null, val creditLine: String? = null, val copyrightNotice: String? = null,
        val creators: List<String>? = null, val headline: String? = null
    ) {
        fun applyTo(metadata: RegularCatalog.Metadata): RegularCatalog.Metadata =
            metadata.copy(name = name ?: metadata.name, rating = rating ?: metadata.rating,
                tags = tags ?: metadata.tags, colorLabel = color ?: metadata.colorLabel,
                description = description ?: metadata.description, creditLine = creditLine ?: metadata.creditLine,
                copyrightNotice = copyrightNotice ?: metadata.copyrightNotice, creators = creators ?: metadata.creators,
                headline = headline ?: metadata.headline)
    }

    data class TitleCaption(val title: String, val caption: String) {
        init {
            require(title.length in 1..RegularCatalog.MAX_NAME_CHARS && title.trim() == title &&
                title.none(Char::isISOControl) && Charsets.UTF_8.newEncoder().canEncode(title) &&
                caption == RegularCatalog.normalizeDescription(caption)) { "Invalid Catalog title or caption." }
        }
    }

    class Malformed(message: String, cause: Throwable? = null) : IOException(message, cause)

    fun read(source: InputStream, checkActive: () -> Unit = {}): Patch =
        packet(readRoot(source, checkActive), checkActive)

    private fun readRoot(source: InputStream, checkActive: () -> Unit): Element {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            checkActive()
            val count = source.read(buffer, 0, minOf(buffer.size, MAX_BYTES - bytes.size() + 1))
            if (count < 0) break
            if (count == 0 || bytes.size() + count > MAX_BYTES) throw Malformed("XMP exceeds the supported file size.")
            bytes.write(buffer, 0, count)
        }
        val xml = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString().removePrefix("\uFEFF")
        } catch (error: CharacterCodingException) {
            throw Malformed("The sidecar must be UTF-8 XMP.", error)
        }
        // XML's declaration opener is case-sensitive. Strict UTF-8 decoding leaves no
        // alternate byte encoding for it, and SAX's external resolver denies any URI.
        if ("<!DOCTYPE" in xml) throw Malformed("XMP document type declarations are unsupported.")
        val parsed = try {
            val node = PacketReader(checkActive)
            val reader = SAXParserFactory.newInstance().apply {
                isNamespaceAware = true
                isValidating = false
            }.newSAXParser().xmlReader
            reader.setFeature("http://xml.org/sax/features/external-general-entities", false)
            reader.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            reader.entityResolver = org.xml.sax.EntityResolver { _, _ -> throw SAXException("External XMP entities are disabled.") }
            reader.contentHandler = node
            reader.errorHandler = node
            reader.parse(InputSource(StringReader(xml)))
            node.root ?: throw Malformed("The file does not contain an XMP RDF packet.")
        } catch (error: SAXException) {
            throw Malformed("The XMP sidecar is invalid or uses unsupported metadata.", error)
        } catch (error: ParserConfigurationException) {
            throw Malformed("The XMP parser is unavailable.", error)
        }
        checkActive()
        return parsed
    }

    fun write(metadata: RegularCatalog.Metadata): ByteArray {
        require(metadata.rating in 0..5)
        val label = safeName(metadata.name)
        val description = safeDescription(metadata.description)
        val tags = requireNotNull(RegularCatalog.normalizeTags(metadata.tags)).sorted()
        val xml = buildString {
            appendLine("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
            appendLine("<x:xmpmeta xmlns:x=\"$META\">")
            appendLine("  <rdf:RDF xmlns:rdf=\"$RDF\">")
            appendLine("    <rdf:Description rdf:about=\"\" xmlns:dc=\"$DC\" xmlns:xmp=\"$XMP\">")
            appendLine("      <xmp:Rating>${metadata.rating}</xmp:Rating>")
            metadata.colorLabel?.let { color ->
                appendLine("      <photoshop:LabelColor xmlns:photoshop=\"$PHOTOSHOP\">${color.name.lowercase(java.util.Locale.ROOT)}</photoshop:LabelColor>")
            }
            appendLine("      <dc:title><rdf:Alt><rdf:li xml:lang=\"x-default\">${xmlText(label)}</rdf:li></rdf:Alt></dc:title>")
            if (description.isNotEmpty()) {
                val text = xmlText(description, allowNewline = true, allowTab = true)
                appendLine("      <dc:description><rdf:Alt><rdf:li xml:lang=\"x-default\">$text</rdf:li></rdf:Alt></dc:description>")
            }
            metadata.headline?.let {
                appendLine("      <photoshop:Headline xmlns:photoshop=\"$PHOTOSHOP\">${xmlText(safeHeadline(it))}</photoshop:Headline>")
            }
            metadata.creditLine?.let { line ->
                appendLine("      <photoshop:Credit xmlns:photoshop=\"$PHOTOSHOP\">${xmlText(safeCredit(line))}</photoshop:Credit>")
            }
            metadata.copyrightNotice?.let { notice ->
                val text = xmlText(safeCopyrightNotice(notice), allowNewline = true, allowTab = true)
                appendLine("      <dc:rights><rdf:Alt><rdf:li xml:lang=\"x-default\">$text</rdf:li></rdf:Alt></dc:rights>")
            }
            metadata.creators?.let { creators ->
                appendLine("      <dc:creator><rdf:Seq>")
                for (name in safeCreators(creators)) appendLine("        <rdf:li>${xmlText(name)}</rdf:li>")
                appendLine("      </rdf:Seq></dc:creator>")
            }
            appendLine("      <dc:subject><rdf:Bag>")
            for (tag in tags) appendLine("        <rdf:li>${xmlText(tag)}</rdf:li>")
            appendLine("      </rdf:Bag></dc:subject>")
            appendLine("    </rdf:Description>")
            appendLine("  </rdf:RDF>")
            appendLine("</x:xmpmeta>")
        }.toByteArray(Charsets.UTF_8)
        require(xml.size <= MAX_BYTES)
        return xml
    }

    /** Interprets only the IPTC Core credit and x-default usage terms in an embedded packet. */
    fun readJpegRights(source: InputStream, checkActive: () -> Unit = {}): RegularJpegRights? =
        readJpegRights(source, includeCopyright = false, checkActive = checkActive)

    fun readJpegRights(source: InputStream, includeCopyright: Boolean, checkActive: () -> Unit = {}): RegularJpegRights? {
        val rdf = findRdf(readRoot(source, checkActive))
        var capturedCredit: String? = null
        var capturedUsage: Element? = null
        var capturedCopyright: Element? = null
        var resource: String? = null
        for (entry in rdf.children.filter { it.name == description }) {
            checkActive()
            val nodes = entry.children.filter {
                it.name == credit || it.name == usageTerms || (includeCopyright && it.name == copyright)
            }
            val compactCredit = entry.attributes[credit]
            if (usageTerms in entry.attributes) throw Malformed("Rights usage terms require language alternatives.")
            if (includeCopyright && copyright in entry.attributes)
                throw Malformed("XMP copyright notices require language alternatives.")
            if (compactCredit == null && nodes.isEmpty()) continue
            if (Name(RDF, "nodeID") in entry.attributes || Name(RDF, "ID") in entry.attributes)
                throw Malformed("XMP metadata for RDF nodes is unsupported.")
            val subject = entry.attributes[about].orEmpty()
            if (resource != null && resource != subject)
                throw Malformed("XMP includes metadata for more than one resource.")
            resource = subject
            if (compactCredit != null) {
                if (capturedCredit != null) throw Malformed("The XMP credit line occurs more than once.")
                capturedCredit = compactCredit
            }
            for (node in nodes) {
                if (node.name == credit) {
                    if (capturedCredit != null) throw Malformed("The XMP credit line occurs more than once.")
                    capturedCredit = node.plainText()
                } else if (node.name == usageTerms) {
                    if (capturedUsage != null) throw Malformed("XMP rights usage terms occur more than once.")
                    capturedUsage = node
                } else {
                    if (capturedCopyright != null) throw Malformed("The XMP copyright notice occurs more than once.")
                    capturedCopyright = node
                }
            }
        }
        val line = capturedCredit?.trim()?.also {
            if (!RegularJpegRights.validCredit(it)) throw Malformed("Invalid XMP credit line.")
        }
        val terms = capturedUsage?.let { node ->
            readDefaultAlternative(node, "rights usage terms") { raw ->
                raw.trim().also {
                    if (!RegularJpegRights.validTerms(it)) throw Malformed("Invalid XMP rights usage terms.")
                }
            }
        }
        val notice = capturedCopyright?.let { readDefaultAlternative(it, "copyright notice", ::safeCopyrightNotice) }
            ?.takeIf(String::isNotEmpty)
        checkActive()
        return if (line == null && terms == null && notice == null) null else RegularJpegRights(line, terms, notice)
    }

    fun writeJpegRights(rights: RegularJpegRights): ByteArray = writeJpegExportMetadata(rights, null)

    fun writeJpegExportMetadata(rights: RegularJpegRights?, text: TitleCaption?): ByteArray = buildString {
        require(rights != null || text != null)
        appendLine("<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>")
        appendLine("<x:xmpmeta xmlns:x=\"$META\">")
        appendLine("  <rdf:RDF xmlns:rdf=\"$RDF\">")
        val dcNamespace = if (rights?.copyrightNotice != null || text != null) " xmlns:dc=\"$DC\"" else ""
        appendLine("    <rdf:Description rdf:about=\"\" xmlns:photoshop=\"$PHOTOSHOP\" xmlns:xmpRights=\"$XMP_RIGHTS\"$dcNamespace>")
        text?.let {
            appendLine("      <dc:title><rdf:Alt><rdf:li xml:lang=\"x-default\">${xmlText(it.title)}</rdf:li></rdf:Alt></dc:title>")
            if (it.caption.isNotEmpty()) {
                val escaped = xmlText(it.caption, allowNewline = true, allowTab = true)
                appendLine("      <dc:description><rdf:Alt><rdf:li xml:lang=\"x-default\">$escaped</rdf:li></rdf:Alt></dc:description>")
            }
        }
        rights?.creditLine?.let {
            appendLine("      <photoshop:Credit>${xmlText(it)}</photoshop:Credit>")
        }
        rights?.copyrightNotice?.let {
            val notice = xmlText(it, allowNewline = true, allowTab = true)
            appendLine("      <dc:rights><rdf:Alt><rdf:li xml:lang=\"x-default\">$notice</rdf:li></rdf:Alt></dc:rights>")
        }
        rights?.usageTerms?.let {
            appendLine("      <xmpRights:UsageTerms><rdf:Alt><rdf:li xml:lang=\"x-default\">" +
                xmlText(it, allowNewline = true) + "</rdf:li></rdf:Alt></xmpRights:UsageTerms>")
        }
        appendLine("    </rdf:Description>")
        appendLine("  </rdf:RDF>")
        appendLine("</x:xmpmeta>")
        append("<?xpacket end=\"w\"?>")
    }.toByteArray(Charsets.UTF_8).also { require(it.size <= RegularJpegXmp.MAX_WRITTEN_PACKET_BYTES) }

    private fun findRdf(root: Element): Element = if (root.name == rdfRoot) root else {
        if (root.name !in setOf(Name(META, "xmpmeta"), Name(META, "xapmeta")))
            throw Malformed("The file does not contain an XMP RDF packet.")
        root.children.singleOrNull()?.takeIf { it.name == rdfRoot }
            ?: throw Malformed("The file does not contain exactly one XMP RDF packet.")
    }

    private fun packet(root: Element, checkActive: () -> Unit): Patch {
        val rdf = findRdf(root)
        checkCreatorPlacement(root, rdf, checkActive)
        val fields = linkedMapOf<Name, Element>()
        var resource: String? = null
        var ratingAttribute: String? = null
        var colorAttribute: String? = null
        var creditAttribute: String? = null
        var headlineAttribute: String? = null
        val known = setOf(rating, title, caption, keywords, colorLabel, credit, copyright, creator, headline)
        for (entry in rdf.children.filter { it.name == description }) {
            checkActive()
            if (copyright in entry.attributes) throw Malformed("XMP copyright notices require language alternatives.")
            val nodes = entry.children.filter { it.name in known }
            val rawRating = entry.attributes[rating]
            val rawColor = entry.attributes[colorLabel]
            val rawCredit = entry.attributes[credit]
            val rawHeadline = entry.attributes[headline]
            if (rawRating == null && rawColor == null && rawCredit == null && rawHeadline == null && nodes.isEmpty()) continue
            if (Name(RDF, "nodeID") in entry.attributes || Name(RDF, "ID") in entry.attributes)
                throw Malformed("XMP metadata for RDF nodes is unsupported.")
            val subject = entry.attributes[about].orEmpty()
            if (resource != null && resource != subject)
                throw Malformed("XMP includes metadata for more than one resource.")
            resource = subject
            if (rawRating != null) {
                if (ratingAttribute != null) throw Malformed("The XMP rating occurs more than once.")
                ratingAttribute = rawRating
            }
            if (rawColor != null) {
                if (colorAttribute != null) throw Malformed("The XMP color label occurs more than once.")
                colorAttribute = rawColor
            }
            if (rawCredit != null) {
                if (creditAttribute != null) throw Malformed("The XMP credit line occurs more than once.")
                creditAttribute = rawCredit
            }
            if (rawHeadline != null) {
                if (headlineAttribute != null) throw Malformed("The XMP headline occurs more than once.")
                headlineAttribute = rawHeadline
            }
            for (node in nodes) {
                if (fields.put(node.name, node) != null) throw Malformed("An XMP field occurs more than once.")
            }
        }
        if (ratingAttribute != null && rating in fields) throw Malformed("The XMP rating occurs more than once.")
        if (colorAttribute != null && colorLabel in fields) throw Malformed("The XMP color label occurs more than once.")
        if (creditAttribute != null && credit in fields) throw Malformed("The XMP credit line occurs more than once.")
        if (headlineAttribute != null && headline in fields) throw Malformed("The XMP headline occurs more than once.")
        val stars = (ratingAttribute ?: fields[rating]?.plainText())?.trim()?.let {
            val number = if (integralDecimal.matches(it)) it.substringBefore('.').toIntOrNull() else null
            if (number == null || number !in 0..5) throw Malformed("This XMP subset accepts whole-number ratings from 0 to 5.")
            number
        }
        val name = fields[title]?.let { readDefaultAlternative(it, "title", ::safeName) }
        val description = fields[caption]?.let { readDefaultAlternative(it, "description", ::safeDescription) }
        val copyrightNotice = fields[copyright]?.let { readDefaultAlternative(it, "copyright notice", ::safeCopyrightNotice) }
        val creators = fields[creator]?.let(::readCreators)
        val tags = fields[keywords]?.let(::readKeywords)
        val colorText = (colorAttribute ?: fields[colorLabel]?.plainText())?.trim()
        val color = colorText?.let { text ->
            RegularCatalog.ColorLabel.entries.firstOrNull { it.label.equals(text, ignoreCase = true) }
        }
        val creditLine = (creditAttribute ?: fields[credit]?.plainText())?.let(::safeCredit)
        val headlineText = (headlineAttribute ?: fields[headline]?.plainText())?.let(::safeHeadline)
        if (name == null && stars == null && tags == null && color == null && description == null &&
            creditLine == null && copyrightNotice == null && creators == null && headlineText == null) {
            throw Malformed("No supported photo metadata was found.")
        }
        return Patch(name, stars, tags, color, description, creditLine, copyrightNotice, creators, headlineText)
    }

    private fun checkCreatorPlacement(root: Element, rdf: Element, checkActive: () -> Unit) {
        val descriptionCreators = rdf.children.filter { it.name == description }
            .flatMap { entry -> entry.children.filter { it.name == creator } }.toSet()
        fun inspect(node: Element) {
            checkActive()
            if (creator in node.attributes || (node.name == creator && node !in descriptionCreators)) {
                throw Malformed("XMP creators require an ordered sequence on the photo description.")
            }
            node.children.forEach(::inspect)
        }
        inspect(root)
    }

    private fun readCreators(node: Element): List<String> {
        val sequence = node.container(Name(RDF, "Seq"))
        if (sequence.children.size > RegularCatalog.MAX_CREATORS_PER_ITEM) {
            throw Malformed("The XMP creator list exceeds the catalog limit.")
        }
        return safeCreators(sequence.children.map { entry ->
            if (entry.name != item) throw Malformed("Invalid XMP creator entry.")
            entry.plainText()
        })
    }

    private fun safeCreators(creators: List<String>): List<String> =
        RegularCatalog.normalizeCreators(creators) ?: throw Malformed("Invalid or duplicate XMP creator name.")

    private fun readDefaultAlternative(node: Element, property: String, validate: (String) -> String): String? {
        val alt = node.container(Name(RDF, "Alt"))
        val seen = HashSet<String>()
        var value: String? = null
        for (child in alt.children) {
            val locale = child.attributes[language]?.lowercase()
            if (child.name != item || locale.isNullOrBlank() || !seen.add(locale) ||
                child.attributes.keys != setOf(language) || child.children.isNotEmpty())
                throw Malformed("Invalid XMP $property language alternatives.")
            if (locale == "x-default") value = validate(child.text.toString())
        }
        return value
    }

    private fun readKeywords(node: Element): Set<String> {
        val bag = node.container(Name(RDF, "Bag"))
        if (bag.children.size > RegularCatalog.MAX_TAGS_PER_ITEM)
            throw Malformed("The XMP keyword list exceeds the catalog limit.")
        val tags = bag.children.map { candidate ->
            if (candidate.name != item) throw Malformed("Invalid XMP keyword entry.")
            candidate.plainText()
        }.toSet()
        return RegularCatalog.normalizeTags(tags) ?: throw Malformed("Invalid XMP keyword text.")
    }

    private fun safeName(value: String): String {
        val cleaned = value.trim()
        if (cleaned.length !in 1..RegularCatalog.MAX_NAME_CHARS || cleaned.any(Char::isISOControl))
            throw Malformed("Invalid XMP title text.")
        return cleaned
    }

    private fun safeDescription(value: String): String = RegularCatalog.normalizeDescription(value)
        ?: throw Malformed("Invalid XMP description text.")

    private fun safeCopyrightNotice(value: String): String = RegularCatalog.normalizeCopyrightNotice(value)
        ?: throw Malformed("Invalid XMP copyright notice.")

    private fun safeHeadline(value: String): String = RegularCatalog.normalizeHeadline(value)
        ?: throw Malformed("Invalid XMP headline.")

    private fun safeCredit(value: String): String = RegularCatalog.normalizeCreditLine(value)
        ?: throw Malformed("Invalid XMP credit line.")

    private fun xmlText(value: String, allowNewline: Boolean = false, allowTab: Boolean = false): String = buildString {
        var offset = 0
        while (offset < value.length) {
            val point = Character.codePointAt(value, offset)
            if (!(allowNewline && point == 0xA) && !(allowTab && point == 0x9) &&
                point !in 0x20..0xD7FF && point !in 0xE000..0xFFFD && point !in 0x10000..0x10FFFF)
                throw Malformed("Metadata contains a character outside XML 1.0.")
            when (point) {
                0x26 -> append("&amp;")
                0x3C -> append("&lt;")
                0x3E -> append("&gt;")
                else -> appendCodePoint(point)
            }
            offset += Character.charCount(point)
        }
    }

    private class Element(val name: Name, val attributes: Map<Name, String>) {
        val text = StringBuilder()
        val children = mutableListOf<Element>()

        fun plainText(): String {
            if (children.isNotEmpty() || attributes.isNotEmpty()) throw Malformed("Invalid simple XMP property.")
            return text.toString()
        }

        fun container(name: Name): Element {
            val body = children.singleOrNull()
            if (body == null || body.name != name || attributes.isNotEmpty() || text.isNotBlank() ||
                body.attributes.isNotEmpty() || body.text.isNotBlank()) throw Malformed("Invalid XMP array property.")
            return body
        }
    }

    private class PacketReader(private val checkActive: () -> Unit) : DefaultHandler() {
        private val stack = mutableListOf<Element>()
        private var count = 0
        var root: Element? = null
            private set

        override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
            checkActive()
            if (++count > MAX_ELEMENTS || stack.size >= MAX_DEPTH || attributes.length > MAX_ATTRIBUTES)
                throw SAXException("XMP XML structure exceeds the supported limits.")
            val element = Element(Name(uri, localName), buildMap {
                for (index in 0 until attributes.length)
                    put(Name(attributes.getURI(index), attributes.getLocalName(index)), attributes.getValue(index))
            })
            if (stack.isEmpty()) root = element else stack.last().children += element
            stack += element
        }

        override fun characters(source: CharArray, start: Int, length: Int) {
            checkActive()
            stack.lastOrNull()?.text?.append(source, start, length)
        }

        override fun endElement(uri: String, localName: String, qName: String) { stack.removeAt(stack.lastIndex) }

        override fun error(e: SAXParseException) { throw e }
        override fun fatalError(e: SAXParseException) { throw e }
    }
}
