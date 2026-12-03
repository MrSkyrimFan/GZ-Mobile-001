package com.greenezone.gzphotoeditor.editor

import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class RegularCatalogXmpTest {
    @Test fun vendorPrefixesWrappedPacketAndDefaultTitleImportOnlyTheThreePresentFields() {
        val input = """<?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?>
            <m:xmpmeta xmlns:m="adobe:ns:meta/">
            <r:RDF xmlns:r="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
            <r:Description r:about="" xmlns:c="http://purl.org/dc/elements/1.1/"
                xmlns:x="http://ns.adobe.com/xap/1.0/" xmlns:raw="urn:catalog-fixture:raw" x:Rating="4.0">
                <c:title><r:Alt>
                    <r:li xml:lang="x-default">Café &amp; 山</r:li>
                    <r:li xml:lang="es">Un título alternativo</r:li>
                </r:Alt></c:title>
                <c:subject><r:Bag><r:li>Night</r:li><r:li>東京</r:li></r:Bag></c:subject>
                <raw:Crop><x:Rating>1</x:Rating></raw:Crop>
            </r:Description></r:RDF></m:xmpmeta>
            <?xpacket end="w"?>""".trimIndent()
        val original = RegularCatalog.Metadata("old", 2, RegularCatalog.Flag.PICKED, setOf("old"))
        val patch = read(input)
        assertEquals(RegularCatalog.Metadata("Café & 山", 4, RegularCatalog.Flag.PICKED, setOf("night", "東京")),
            patch.applyTo(original))

        val emptyBag = read(packet("<c:subject><r:Bag/></c:subject>"))
        assertEquals(original.copy(tags = emptySet()), emptyBag.applyTo(original))
        assertEquals(original.copy(rating = 0), read(packet("<x:Rating>0</x:Rating>")).applyTo(original))

        val output = RegularCatalogXmp.write(original.copy(name = "Á & <β> 山", tags = setOf("niño", "東京")))
        val xml = output.toString(Charsets.UTF_8)
        assertTrue(xml.contains("Á &amp; &lt;β&gt; 山"))
        assertFalse(xml.contains("PICKED"))
        assertEquals(RegularCatalogXmp.Patch("Á & <β> 山", 2, setOf("niño", "東京")),
            RegularCatalogXmp.read(output.inputStream()))
    }

    @Test fun defaultDescriptionIsLosslessAndAnExplicitEmptyDiffersFromAbsence() {
        val before = RegularCatalog.Metadata("Old", 2, description = "Keep this")
        val text = "  Café & <山>\n\tNight 🦊  "
        val patch = read(packet("<c:description><r:Alt><r:li xml:lang=\"es\">Alternativa</r:li>" +
            "<r:li xml:lang=\"x-default\">  Café &amp; &lt;山&gt;&#10;&#9;Night 🦊  </r:li></r:Alt></c:description>"))
        assertEquals(before.copy(description = text), patch.applyTo(before))
        val xml = RegularCatalogXmp.write(patch.applyTo(before)).toString(Charsets.UTF_8)
        assertTrue(xml.contains("<dc:description><rdf:Alt><rdf:li xml:lang=\"x-default\">"))
        assertTrue(xml.contains("  Café &amp; &lt;山&gt;\n\tNight 🦊  "))
        assertFalse(xml.contains("Alternativa"))
        assertEquals(text, read(xml).description)
        assertFalse(RegularCatalogXmp.write(before.copy(description = "")).toString(Charsets.UTF_8)
            .contains("<dc:description>"))

        val localizedOnly = "<c:description><r:Alt><r:li xml:lang=\"en\">Localized</r:li></r:Alt></c:description>"
        assertEquals(before.copy(rating = 3), read(packet("<x:Rating>3</x:Rating>" + localizedOnly)).applyTo(before))
        assertEquals(before.copy(rating = 3), read(packet("<x:Rating>3</x:Rating>")).applyTo(before))
        val clear = read(packet("<c:description><r:Alt><r:li xml:lang=\"x-default\"/></r:Alt></c:description>"))
        assertEquals("", clear.description)
        assertEquals(before.copy(description = ""), clear.applyTo(before))
        assertThrows(RegularCatalogXmp.Malformed::class.java) { read(packet(localizedOnly)) }
    }

    @Test fun copyrightNoticeUsesOnlyTheDefaultAlternativeAndKeepsExplicitClear() {
        val before = RegularCatalog.Metadata("Photo", rating = 2, description = "Description", creditLine = "Credit",
            copyrightNotice = "© Author")
        val localized = "<r:li xml:lang=\"de\">Lokaler Hinweis</r:li>"
        fun rights(items: String) = "<c:rights><r:Alt>$items</r:Alt></c:rights>"
        val empty = "<r:li xml:lang=\"x-default\"/>"
        val populated = "<r:li xml:lang=\"x-default\">  © A &amp; &lt;山&gt;&#10;Café  </r:li>"
        val changed = before.copy(copyrightNotice = "  © A & <山>\nCafé  ")
        assertEquals(changed, read(packet(rights(populated + localized))).applyTo(before))
        val output = RegularCatalogXmp.write(changed).toString(Charsets.UTF_8)
        assertTrue(output.contains("<dc:rights><rdf:Alt><rdf:li xml:lang=\"x-default\">"))
        assertFalse(output.contains("Lokaler Hinweis"))
        assertEquals(changed.copyrightNotice, read(output).copyrightNotice)
        assertEquals(before.copy(rating = 3), read(packet("<x:Rating>3</x:Rating>" + rights(localized))).applyTo(before))
        assertThrows(RegularCatalogXmp.Malformed::class.java) { read(packet(rights(localized))) }

        val clear = read(packet(rights(empty)))
        assertEquals(before.copy(copyrightNotice = ""), clear.applyTo(before))
        assertEquals("", read(RegularCatalogXmp.write(clear.applyTo(before)).toString(Charsets.UTF_8)).copyrightNotice)
        val absent = RegularCatalogXmp.write(before.copy(copyrightNotice = null)).toString(Charsets.UTF_8)
        assertFalse(absent.contains("<dc:rights>"))
        assertNull(read(absent).copyrightNotice)
        val malformed = listOf(
            packet("", "c:rights=\"Not an Alt\""),
            packet(rights(empty) + rights(populated)),
            packet(rights(empty + "<r:li xml:lang=\"X-DEFAULT\">Duplicate</r:li>")),
            packet("<c:rights><r:Seq>$empty</r:Seq></c:rights>"),
            packet(rights("<r:li xml:lang=\"x-default\">" +
                "x".repeat(RegularCatalog.MAX_COPYRIGHT_NOTICE_CHARS + 1) + "</r:li>"))
        )
        for (xml in malformed) assertThrows(RegularCatalogXmp.Malformed::class.java) { read(xml) }
    }

    @Test fun creatorsUseAnOrderedUnicodeSequenceWithExplicitEmptyAndAbsentValues() {
        val original = RegularCatalog.Metadata("Photo", rating = 1, creators = listOf("Previous"))
        val names = listOf("東京 🦊", "Café & <Press>, Á")
        val sequence = "<c:creator><r:Seq><r:li>東京 🦊</r:li>" +
            "<r:li>Café &amp; &lt;Press&gt;, Á</r:li></r:Seq></c:creator>"
        val updated = read(packet(sequence)).applyTo(original)
        assertEquals(original.copy(creators = names), updated)
        val output = RegularCatalogXmp.write(updated).toString(Charsets.UTF_8)
        assertTrue(output.contains("<dc:creator><rdf:Seq>"))
        assertTrue(output.indexOf("東京 🦊") < output.indexOf("Café &amp; &lt;Press&gt;, Á"))
        assertEquals(names, read(output).creators)

        val absent = read(packet("<x:Rating>2</x:Rating>"))
        assertNull(absent.creators)
        assertEquals(original.copy(rating = 2), absent.applyTo(original))
        assertFalse(RegularCatalogXmp.write(original.copy(creators = null)).toString(Charsets.UTF_8)
            .contains("<dc:creator>"))
        val clear = read(packet("<c:creator><r:Seq/></c:creator>"))
        assertEquals(emptyList<String>(), clear.creators)
        assertEquals(original.copy(creators = emptyList()), clear.applyTo(original))
        assertEquals(emptyList<String>(), RegularCatalogXmp.read(
            RegularCatalogXmp.write(clear.applyTo(original)).inputStream()).creators)
    }

    @Test fun invalidCreatorArraysAndAmbiguousPlacementCannotReturnOtherMetadata() {
        fun creators(items: String) = "<c:creator><r:Seq>$items</r:Seq></c:creator>"
        val entry = "<r:li>Creator</r:li>"
        val malformed = listOf(
            packet("<x:Rating>3</x:Rating>", "c:creator=\"Not a sequence\""),
            packet("<c:creator><r:Bag>$entry</r:Bag></c:creator>"),
            packet("<c:creator>Text without a sequence</c:creator>"),
            packet(creators(entry) + creators(entry)),
            packet(creators(entry + "<r:li> Creator </r:li>")),
            packet(creators("<r:li/>")),
            packet(creators("<r:_1>Creator</r:_1>")),
            packet(creators("<r:li xml:lang=\"fr\">Auteur</r:li>")),
            packet(creators("<r:li r:resource=\"urn:person\"/>")),
            packet(creators("<r:li><r:Description/></r:li>")),
            packet(creators("<r:li>${"A".repeat(121)}</r:li>")),
            packet(creators((1..17).joinToString("") { "<r:li>Creator $it</r:li>" })),
            packet("<x:Rating>3</x:Rating><x:Unknown>${creators(entry)}</x:Unknown>"),
            packet(creators(entry)).replace("</r:RDF>",
                "<r:Description r:about=\"another-photo\">${creators(entry)}</r:Description></r:RDF>")
        )
        for (xml in malformed) assertThrows(RegularCatalogXmp.Malformed::class.java) { read(xml) }
    }

    @Test fun malformedDuplicateOversizedAndDtdPacketsCannotReturnAPatch() {
        val duplicate = packet("<x:Rating>5</x:Rating>", "x:Rating=\"3\"")
        val properties = listOf(
            "<x:Rating>-1</x:Rating>",
            "<x:Rating>4.6</x:Rating>",
            "<x:Rating>9</x:Rating>",
            "<x:Rating r:resource=\"urn:untrusted\"/>",
            "<c:title><r:Alt><r:li xml:lang=\"x-default\">One</r:li><r:li xml:lang=\"X-DEFAULT\">Two</r:li></r:Alt></c:title>",
            "<c:subject><r:Seq><r:li>A</r:li></r:Seq></c:subject>",
            "<c:description><r:Seq><r:li xml:lang=\"x-default\">Text</r:li></r:Seq></c:description>",
            "<c:description><r:Alt><r:li xml:lang=\"x-default\">One</r:li>" +
                "<r:li xml:lang=\"X-DEFAULT\">Two</r:li></r:Alt></c:description>",
            "<c:description><r:Alt><r:li xml:lang=\"x-default\"><r:Alt/></r:li></r:Alt></c:description>",
            "<c:description><r:Alt><r:li xml:lang=\"x-default\">" +
                "x".repeat(2_049) + "</r:li></r:Alt></c:description>",
            "<c:subject><r:Bag>" + "<r:li>A</r:li>".repeat(33) + "</r:Bag></c:subject>",
            "<x:Rating>&unknown;</x:Rating>",
            "<x:Label>Only unsupported data</x:Label>",
            "<x:Rating>5</x:Rating>" + "<x:Label>".repeat(25) + "</x:Label>".repeat(25),
            "<x:Rating>5</x:Rating>" + "<x:Label/>".repeat(1_025)
        ).map { packet(it) }
        val dtd = "<!DOCTYPE r:RDF SYSTEM \"urn:gz:test:blocked\">" + packet("<x:Rating>5</x:Rating>")
        for (xml in properties + listOf(duplicate, dtd)) {
            assertThrows(RegularCatalogXmp.Malformed::class.java) { read(xml) }
        }
        val secondResource = packet("<x:Rating>4</x:Rating>").replace("</r:RDF>",
            "<r:Description r:about=\"urn:other\"><x:Rating>5</x:Rating></r:Description></r:RDF>")
        assertThrows(RegularCatalogXmp.Malformed::class.java) { read(secondResource) }
        assertThrows(RegularCatalogXmp.Malformed::class.java) {
            RegularCatalogXmp.read(ByteArray(RegularCatalogXmp.MAX_BYTES + 1).inputStream())
        }
        assertThrows(RegularCatalogXmp.Malformed::class.java) {
            RegularCatalogXmp.read(byteArrayOf(0xC3.toByte(), 0x28).inputStream())
        }
        val canceled = CancellationException("The XMP import was canceled")
        assertSame(canceled, assertThrows(CancellationException::class.java) {
            RegularCatalogXmp.read(packet("<x:Rating>4</x:Rating>").byteInputStream()) { throw canceled }
        })
    }

    private fun read(xml: String) = RegularCatalogXmp.read(xml.byteInputStream())
    private fun packet(body: String, attributes: String = "") =
        """<r:RDF xmlns:r="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
            xmlns:c="http://purl.org/dc/elements/1.1/" xmlns:x="http://ns.adobe.com/xap/1.0/">
            <r:Description r:about="" $attributes>$body</r:Description></r:RDF>""".trimIndent()
}
