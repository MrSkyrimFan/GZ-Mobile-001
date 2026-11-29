package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularJpegRightsTest {
    @Test fun creditAndTermsUseStandardRdfNamespacesAndPreserveUnicode() {
        val fields = RegularJpegRights("© Foto <Luz> & 影像", "Credit the artist.\nUso editorial & educativo.")
        val packet = RegularCatalogXmp.writeJpegRights(fields)
        val xml = packet.toString(Charsets.UTF_8)
        assertTrue("xmlns:photoshop=\"http://ns.adobe.com/photoshop/1.0/\"" in xml)
        assertTrue("xmlns:xmpRights=\"http://ns.adobe.com/xap/1.0/rights/\"" in xml)
        assertTrue("<photoshop:Credit>© Foto &lt;Luz&gt; &amp; 影像</photoshop:Credit>" in xml)
        assertTrue("<rdf:li xml:lang=\"x-default\">Credit the artist.\nUso editorial &amp; educativo." in xml)
        assertEquals(fields, RegularCatalogXmp.readJpegRights(packet.inputStream()))
        assertThrows(IllegalArgumentException::class.java) { RegularJpegRights("Credit\nline") }
        assertThrows(IllegalArgumentException::class.java) { RegularJpegRights(usageTerms = "invalid\u0000") }
    }

    @Test fun embeddedPacketReadsByNamespaceAndRejectsDuplicatesOrExternalEntities() {
        val xml = """
            <r:RDF xmlns:r="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                   xmlns:c="http://ns.adobe.com/photoshop/1.0/"
                   xmlns:u="http://ns.adobe.com/xap/1.0/rights/">
                <r:Description r:about="" c:Credit="Catalog &amp; Museum">
                    <u:UsageTerms><r:Alt><r:li xml:lang="fr">Autres droits</r:li>
                        <r:li xml:lang="X-Default">Limited use ©.</r:li></r:Alt></u:UsageTerms>
                </r:Description>
            </r:RDF>
        """.trimIndent()
        val expected = RegularJpegRights("Catalog & Museum", "Limited use ©.")
        assertEquals(expected, RegularCatalogXmp.readJpegRights(xml.byteInputStream()))
        val unsupported = listOf(
            xml.replace("<u:UsageTerms>", "<c:Credit>Duplicate</c:Credit><u:UsageTerms>"),
            xml.replace("lang=\"fr\"", "lang=\"x-default\""),
            xml.replace("c:Credit", "u:UsageTerms"),
            """<!DOCTYPE r:RDF [<!ENTITY ref SYSTEM "file:///unopened-rights">]>""" + xml
        )
        for (bad in unsupported) {
            assertThrows(RegularCatalogXmp.Malformed::class.java) { RegularCatalogXmp.readJpegRights(bad.byteInputStream()) }
        }
        assertNull(RegularCatalogXmp.readJpegRights(xml.replace("c:Credit=\"Catalog &amp; Museum\"", "")
            .replace("lang=\"X-Default\"", "lang=\"es\"").byteInputStream()))
    }

    @Test fun app1InsertionRetainsTheExactImageBytesAndRejectsAmbiguousPackets() {
        val soi = octets(0xff, 0xd8)
        val jfif = segment(0xe0, "JFIF\u0000".toByteArray(Charsets.US_ASCII))
        val exif = segment(0xe1, "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII))
        val beforeScan = jfif + exif
        val scan = segment(0xda, octets(1, 1, 0, 0, 63, 0)) + octets(15, 0xff, 0, 23, 0xff, 0xd9)
        val suffix = segment(0xe2, octets(1, 2, 3)) + scan
        val jpeg = soi + beforeScan + suffix
        val rights = RegularCatalogXmp.writeJpegRights(RegularJpegRights(usageTerms = "Reuse with permission."))
        val identifier = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.US_ASCII)
        val app1 = segment(0xe1, identifier + rights)
        val output = ByteArrayOutputStream()
        RegularJpegXmp.write(jpeg.inputStream(), output, rights)
        assertArrayEquals(soi + beforeScan + app1 + suffix, output.toByteArray())
        assertArrayEquals(rights, RegularJpegXmp.read(output.toByteArray().inputStream()))
        assertNull(RegularJpegXmp.read(jpeg.inputStream()))
        val duplicate = soi + beforeScan + app1 + app1 + suffix
        val extended = segment(0xe1, "http://ns.adobe.com/xmp/extension/\u0000".toByteArray(Charsets.US_ASCII))
        val ambiguous = listOf(duplicate, soi + beforeScan + extended + suffix, jpeg.copyOfRange(0, 5))
        ambiguous.forEach { bad ->
            assertThrows(IOException::class.java) { RegularJpegXmp.read(bad.inputStream()) }
        }
        assertThrows(IOException::class.java) {
            RegularJpegXmp.write(jpeg.copyOf(jpeg.size - 1).inputStream(), ByteArrayOutputStream(), rights)
        }
        assertThrows(IOException::class.java) {
            RegularJpegXmp.write(output.toByteArray().inputStream(), ByteArrayOutputStream(), rights)
        }
    }

    private fun segment(marker: Int, bytes: ByteArray): ByteArray =
        octets(0xff, marker, (bytes.size + 2) shr 8, (bytes.size + 2) and 255) + bytes

    private fun octets(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }
}
