package com.greenezone.gzphotoeditor.editor

import android.util.Xml
import java.io.StringReader
import java.io.StringWriter
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.math.BigDecimal
import java.util.UUID
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlSerializer

internal object ProOraStackXml {
    private const val MAX_XML_ATTRIBUTES = 32
    private val supportVersion = Regex("0\\.0\\.[1-6]")
    private val numeric = Regex("[+-]?[0-9]{1,10}")

    data class Parsed(
        val version: String, val name: String, val size: ProPixelSize, val roots: List<ProOraNode>,
        val xResolution: Int?, val yResolution: Int?, val metadata: List<ProOraAttribute>,
        val notes: List<ProOraRecordNote>
    )

    fun read(bytes: ByteArray, checkActive: () -> Unit): Parsed {
        rejectUnless(bytes.size in 1..ProOraLimits.MAX_XML_BYTES, "The OpenRaster layer stack exceeds its XML budget.")
        val xml = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        rejectUnless(!xml.contains("<!DOCTYPE", ignoreCase = true), "OpenRaster XML document declarations are unsupported.")
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        parser.setInput(StringReader(xml.removePrefix("\uFEFF")))
        val reader = Reader(parser, checkActive)
        reader.expect(XmlPullParser.START_TAG, "image")
        val attrs = reader.attributes()
        val version = attrs.standard("version")?.takeIf(supportVersion::matches)
            ?: throw ProOraRejected("This OpenRaster version is outside the declared subset.")
        val name = attrs.standard("name") ?: ""
        val width = number(attrs.standard("w"), 1..ProOraLimits.MAX_EDGE, "artboard width")
        val height = number(attrs.standard("h"), 1..ProOraLimits.MAX_EDGE, "artboard height")
        val size = ProPixelSize(width, height)
        rejectUnless(ProOraLimits.supports(size), "This OpenRaster artboard exceeds the pixel budget.")
        val x = attrs.standard("xres")?.let { number(it, 1..Int.MAX_VALUE, "x resolution") }
        val y = attrs.standard("yres")?.let { number(it, 1..Int.MAX_VALUE, "y resolution") }
        rejectUnless((x == null) == (y == null), "OpenRaster must declare both resolutions together.")
        val metadata = reader.metadata(attrs, null, name, setOf("w", "h", "version", "name", "xres", "yres"))
        reader.expect(XmlPullParser.START_TAG, "stack")
        rejectUnless(reader.attributes().isEmpty(), "Root OpenRaster stacks cannot apply additional blending attributes.")
        val roots = reader.children(depth = 0, ancestry = "stack")
        reader.expect(XmlPullParser.END_TAG, "image")
        reader.expect(XmlPullParser.END_DOCUMENT)
        return Parsed(version, name, size, roots, x, y, metadata, reader.notes.toList())
    }

    private class Reader(private val parser: XmlPullParser, private val checkActive: () -> Unit) {
        val notes = mutableListOf<ProOraRecordNote>()
        private val usedIds = mutableSetOf<String>()
        private var layers = 0
        private var groups = 0

        fun expect(event: Int, name: String? = null) {
            rejectUnless(next() == event && (name == null || (parser.name == name && parser.namespace.isNullOrEmpty())),
                "The OpenRaster image or layer stack is incomplete.")
        }

        private fun next(): Int {
            while (true) {
                checkActive()
                when (val event = parser.nextToken()) {
                    XmlPullParser.START_TAG, XmlPullParser.END_TAG, XmlPullParser.END_DOCUMENT -> return event
                    XmlPullParser.COMMENT, XmlPullParser.IGNORABLE_WHITESPACE -> Unit
                    XmlPullParser.TEXT -> rejectUnless(parser.isWhitespace, "OpenRaster layer stacks cannot contain text content.")
                    else -> throw ProOraRejected("The OpenRaster XML uses an unsupported declaration or entity.")
                }
            }
        }

        fun attributes(): List<ProOraAttribute> {
            val count = parser.attributeCount
            rejectUnless(count in 0..MAX_XML_ATTRIBUTES, "An OpenRaster record has too many attributes.")
            return List(count) {
                val namespace = parser.getAttributeNamespace(it).orEmpty()
                val name = parser.getAttributeName(it)
                val value = parser.getAttributeValue(it)
                rejectUnless(ProOraLimits.xmlName.matches(name) && ProOraLimits.text(namespace, 256) &&
                    ProOraLimits.text(value, ProOraLimits.MAX_NOTE_VALUE), "An OpenRaster attribute is malformed.")
                ProOraAttribute(namespace, name, value)
            }.also { fields ->
                rejectUnless(fields.map { it.namespace to it.name }.toSet().size == fields.size,
                    "An OpenRaster record repeats an attribute.")
            }
        }

        fun metadata(
            all: List<ProOraAttribute>, id: String?, label: String, standard: Set<String>, own: Set<String> = emptySet()
        ): List<ProOraAttribute> {
            val retained = all.filterNot {
                (it.namespace.isEmpty() && it.name in standard) ||
                    (it.namespace == ProOraLimits.EXTENSION && it.name in own)
            }
            rejectUnless(retained.size <= ProOraLimits.MAX_ATTRIBUTES, "An OpenRaster record has too much extension metadata.")
            for (field in retained) {
                if (field.namespace.isEmpty()) throw ProOraRejected(
                    "OpenRaster record $label uses an unsupported unqualified attribute ${field.name}.", id)
                notes += ProOraRecordNote(id, label, "Extension attribute ${field.name} was retained with the archive.")
            }
            return retained
        }

        fun children(depth: Int, ancestry: String): List<ProOraNode> {
            val topFirst = mutableListOf<ProOraNode>()
            while (true) {
                val event = next()
                if (event == XmlPullParser.END_TAG) {
                    rejectUnless(parser.name == "stack" && parser.namespace.isNullOrEmpty(),
                        "An OpenRaster group has a mismatched end.")
                    return topFirst.asReversed().toList()
                }
                rejectUnless(event == XmlPullParser.START_TAG && parser.namespace.isNullOrEmpty(),
                    "The OpenRaster stack contains an unsupported essential record.")
                val tag = parser.name
                if (tag != "layer" && tag != "stack") {
                    throw ProOraRejected("The essential OpenRaster record $tag is outside the raster subset.")
                }
                val attrs = attributes()
                val path = "$ancestry/${topFirst.size}/$tag"
                val name = attrs.standard("name") ?: if (tag == "layer") "Layer" else "Group"
                rejectUnless(ProOraLimits.text(name, ProOraLimits.MAX_NAME), "An OpenRaster record name is too long.")
                val imported = attrs.custom("id")
                val id = imported ?: UUID.nameUUIDFromBytes(
                    ("openraster:" + path + ":" + (attrs.standard("src") ?: name)).toByteArray(Charsets.UTF_8)
                ).toString()
                if (!ProMath.validId(id) || !usedIds.add(id)) throw ProOraRejected("A layer or group identity is invalid or duplicated.", id)
                val declaredOpacity = attrs.standard("opacity")
                val groupOpacity = if (tag == "stack" && declaredOpacity != null) {
                    declaredOpacity.trim().toBigDecimalOrNull()?.takeIf { it in BigDecimal.ZERO..BigDecimal.ONE }
                        ?: throw ProOraRejected("An OpenRaster group opacity is invalid.", id)
                } else null
                val opacity = groupOpacity?.toFloat() ?: declaredOpacity?.let {
                    it.toFloatOrNull()?.takeIf { value -> value in 0f..1f }
                        ?: throw ProOraRejected("An OpenRaster layer opacity is invalid.", id)
                } ?: 1f
                val visible = when (attrs.standard("visibility") ?: "visible") {
                    "visible" -> true
                    "hidden" -> false
                    else -> throw ProOraRejected("An OpenRaster layer visibility is invalid.", id)
                }
                val rawBlend = attrs.standard("composite-op") ?: "svg:src-over"
                val blend = ProOraLimits.blends[rawBlend] ?: throw ProOraRejected("This OpenRaster blend mode is unsupported ($rawBlend).", id)
                val standard = setOf("name", "opacity", "visibility", "composite-op", "edit-locked")
                val locked = flag(if (tag == "stack") attrs.custom("edit-locked") ?: attrs.standard("edit-locked")
                    else attrs.standard("edit-locked"), "edit lock", id)
                val node = if (tag == "layer") {
                    rejectUnless(++layers <= ProOraLimits.MAX_LAYERS, "The OpenRaster file has too many layers.")
                    val source = attrs.standard("src") ?: throw ProOraRejected("An OpenRaster layer has no raster resource.", id)
                    if (!ProOraLimits.safePath(source) || !source.endsWith(".png", ignoreCase = true)) {
                        throw ProOraRejected("The layer uses a raster resource outside the declared PNG subset.", id)
                    }
                    val x = attrs.standard("x")?.let { number(it, -ProOraLimits.MAX_OFFSET..ProOraLimits.MAX_OFFSET, "layer x") } ?: 0
                    val y = attrs.standard("y")?.let { number(it, -ProOraLimits.MAX_OFFSET..ProOraLimits.MAX_OFFSET, "layer y") } ?: 0
                    val background = when (attrs.custom("background")) {
                        null -> null
                        "WHITE" -> ProBackground.WHITE
                        "BLACK" -> ProBackground.BLACK
                        else -> throw ProOraRejected("A private canvas background record is invalid.", id)
                    }
                    val fields = metadata(attrs, id, name, standard + setOf("src", "x", "y", "selected"),
                        setOf("id", "background"))
                    expect(XmlPullParser.END_TAG, "layer")
                    ProOraNode.Layer(id, name, source, x, y, opacity, visible, blend, locked,
                        flag(attrs.standard("selected"), "selection", id), background, fields)
                } else {
                    rejectUnless(++groups <= ProOraLimits.MAX_GROUPS && depth < ProOraLimits.MAX_DEPTH,
                        "The OpenRaster group hierarchy exceeds the depth or group limit.")
                    val isolated = when (attrs.standard("isolation") ?: "isolate") {
                        "isolate" -> true
                        "auto" -> false
                        else -> throw ProOraRejected("An OpenRaster group isolation value is invalid.", id)
                    }
                    val ignored = attrs.filter { it.namespace.isEmpty() && it.name in setOf("x", "y") }
                    val fields = metadata(attrs, id, name, standard + setOf("isolation", "x", "y"),
                        setOf("id", "edit-locked")) + ignored.map {
                        ProOraAttribute(ProOraLimits.EXTENSION, "legacy-group-${it.name}", it.value)
                    }
                    if (ignored.isNotEmpty()) notes += ProOraRecordNote(id, name,
                        "Legacy group offsets were retained as metadata. They do not affect baseline placement.")
                    val fractionalRoundedToOne = declaredOpacity?.takeIf {
                        !isolated && opacity == 1f && groupOpacity != null && groupOpacity < BigDecimal.ONE
                    }
                    ProOraNode.Group(id, name, children(depth + 1, path), opacity, visible, blend, locked, isolated,
                        fields, fractionalRoundedToOne)
                }
                topFirst += node
            }
        }
    }

    fun write(project: ProOraPackage, checkActive: () -> Unit): ByteArray {
        val buffer = StringWriter()
        val out = Xml.newSerializer()
        out.setOutput(buffer)
        out.startDocument("UTF-8", true)
        val namespaces = mutableSetOf<String>()
        fun gather(nodes: List<ProOraNode>) {
            for (node in nodes) {
                node.metadata.mapTo(namespaces) { it.namespace }
                if (node is ProOraNode.Group) gather(node.children)
            }
        }
        project.metadata.mapTo(namespaces) { it.namespace }
        gather(project.roots)
        out.setPrefix("gz", ProOraLimits.EXTENSION)
        namespaces.filter { it != ProOraLimits.EXTENSION }.sorted().forEachIndexed { index, uri ->
            out.setPrefix("extra$index", uri)
        }
        out.startTag("", "image")
        rejectUnless(supportVersion.matches(project.version), "This OpenRaster version is outside the declared subset.")
        out.attribute("", "version", project.version)
        out.attribute("", "w", project.size.width.toString())
        out.attribute("", "h", project.size.height.toString())
        if (project.name.isNotEmpty()) out.attribute("", "name", project.name)
        project.xResolution?.let { out.attribute("", "xres", it.toString()) }
        project.yResolution?.let { out.attribute("", "yres", it.toString()) }
        metadata(out, project.metadata)
        out.startTag("", "stack")
        fun put(nodes: List<ProOraNode>) {
            for (node in nodes.asReversed()) {
                checkActive()
                val tag = if (node is ProOraNode.Layer) "layer" else "stack"
                out.startTag("", tag)
                out.attribute("", "name", node.name)
                val fractionalRoundedToOne = (node as? ProOraNode.Group)?.fractionalOpacityRoundedToOne
                out.attribute("", "opacity", fractionalRoundedToOne ?: node.opacity.toString())
                out.attribute("", "visibility", if (node.visible) "visible" else "hidden")
                out.attribute("", "composite-op", ProOraLimits.blend(node.blend, node.id))
                out.attribute(ProOraLimits.EXTENSION, "id", node.id)
                when (node) {
                    is ProOraNode.Layer -> {
                        out.attribute("", "x", node.x.toString())
                        out.attribute("", "y", node.y.toString())
                        out.attribute("", "src", node.source)
                        if (node.locked) out.attribute("", "edit-locked", "true")
                        if (node.selected) out.attribute("", "selected", "true")
                        node.canvasBackground?.let { out.attribute(ProOraLimits.EXTENSION, "background", it.name) }
                        metadata(out, node.metadata)
                    }
                    is ProOraNode.Group -> {
                        out.attribute("", "isolation", if (node.isolated) "isolate" else "auto")
                        if (node.locked) out.attribute(ProOraLimits.EXTENSION, "edit-locked", "true")
                        metadata(out, node.metadata)
                        put(node.children)
                    }
                }
                out.endTag("", tag)
            }
        }
        put(project.roots)
        out.endTag("", "stack")
        out.endTag("", "image")
        out.endDocument()
        return buffer.toString().toByteArray(Charsets.UTF_8).also {
            rejectUnless(it.size <= ProOraLimits.MAX_XML_BYTES, "The OpenRaster layer stack exceeds its XML budget.")
        }
    }

    private fun metadata(out: XmlSerializer, fields: List<ProOraAttribute>) {
        fields.sortedWith(compareBy<ProOraAttribute> { it.namespace }.thenBy { it.name }).forEach {
            out.attribute(it.namespace, it.name, it.value)
        }
    }

    private fun List<ProOraAttribute>.standard(name: String): String? = firstOrNull {
        it.namespace.isEmpty() && it.name == name
    }?.value

    private fun List<ProOraAttribute>.custom(name: String): String? = firstOrNull {
        it.namespace == ProOraLimits.EXTENSION && it.name == name
    }?.value

    private fun number(value: String?, range: IntRange, label: String): Int {
        val parsed = value?.takeIf(numeric::matches)?.toIntOrNull()
        return parsed?.takeIf { it in range } ?: throw ProOraRejected("The OpenRaster $label is invalid.")
    }

    private fun flag(value: String?, label: String, id: String): Boolean = when (value) {
        null, "0", "false" -> false
        "1", "true" -> true
        else -> throw ProOraRejected("An OpenRaster $label flag is invalid.", id)
    }
}
