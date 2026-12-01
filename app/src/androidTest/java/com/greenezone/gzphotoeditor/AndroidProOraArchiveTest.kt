package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ProBlend
import com.greenezone.gzphotoeditor.editor.ProOraArchive
import com.greenezone.gzphotoeditor.editor.ProOraLimits
import com.greenezone.gzphotoeditor.editor.ProOraNode
import com.greenezone.gzphotoeditor.editor.ProOraRejected
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProOraArchiveTest {
    @Test fun independentRasterStackKeepsItsSignedPlacementOrderMetadataSelectionAndResources() {
        val asset = png(16, 12, Color.BLUE)
        val opaque = "Uninterpreted proof".toByteArray()
        val archive = raw(
            """<?xml version="1.0" encoding="UTF-8"?>
                <image xmlns:v="urn:example:openraster-fixture" version="0.0.6" name="External &amp; Proof"
                       w="64" h="64" xres="300" yres="240" v:purpose="preserve">
                    <stack>
                        <stack name="Upper" isolation="isolate" opacity="0.75">
                            <layer name="Blue &quot;sample&quot;" src="data/upper.png" x="-2" y="7"
                                   opacity="0.5" visibility="hidden" composite-op="svg:multiply"
                                   edit-locked="true" selected="true" v:remark="left"/>
                        </stack>
                        <layer name="Lower" src="data/base.png"/>
                    </stack>
                </image>""".trimIndent(),
            "data/upper.png" to asset, "data/base.png" to png(64, 64, Color.RED),
            "metadata/external.txt" to opaque
        )
        val read = ProOraArchive.read(ByteArrayInputStream(archive))
        assertEquals(ProPixelSize(64, 64), read.size)
        assertEquals("External & Proof", read.name)
        assertEquals(300, read.xResolution)
        assertEquals(240, read.yResolution)
        assertEquals(listOf("Lower", "Upper"), read.roots.map { it.name })
        val group = read.roots.last() as ProOraNode.Group
        assertEquals(.75f, group.opacity, 0f)
        assertTrue(group.isolated)
        val layer = group.children.single() as ProOraNode.Layer
        assertEquals("Blue \"sample\"", layer.name)
        assertEquals(-2, layer.x)
        assertEquals(7, layer.y)
        assertEquals(.5f, layer.opacity, 0f)
        assertEquals(ProBlend.MULTIPLY, layer.blend)
        assertFalse(layer.visible)
        assertTrue(layer.locked)
        assertTrue(layer.selected)
        assertEquals("left", layer.metadata.single().value)
        assertArrayEquals(asset, read.images.getValue(layer.source).copyBytes())
        assertArrayEquals(opaque, read.opaqueFiles.getValue("metadata/external.txt").copyBytes())
        assertTrue(read.notes.any { it.recordId == layer.id && it.detail.contains("remark") })

        val output = ByteArrayOutputStream().also { ProOraArchive.write(read, it) }.toByteArray()
        val repeated = ByteArrayOutputStream().also { ProOraArchive.write(read, it) }.toByteArray()
        assertArrayEquals(output, repeated)
        ZipInputStream(ByteArrayInputStream(output)).use { zip ->
            val first = requireNotNull(zip.nextEntry)
            assertEquals("mimetype", first.name)
            assertEquals(ZipEntry.STORED, first.method)
            assertEquals("image/openraster", zip.readBytes().toString(Charsets.US_ASCII))
        }
        val reopened = ProOraArchive.read(ByteArrayInputStream(output))
        assertEquals(read.roots, reopened.roots)
        assertEquals(read.metadata, reopened.metadata)
        assertEquals(layer.id, (reopened.roots.last() as ProOraNode.Group).children.single().id)
        assertArrayEquals(asset, reopened.images.getValue(layer.source).copyBytes())
        assertArrayEquals(opaque, reopened.opaqueFiles.getValue("metadata/external.txt").copyBytes())
        assertArrayEquals(read.merged.copyBytes(), reopened.merged.copyBytes())
        assertArrayEquals(read.thumbnail.copyBytes(), reopened.thumbnail.copyBytes())
    }

    @Test fun incompleteZipMalformedPngAndUnsupportedEssentialsAreRecoverable() {
        val good = png(16, 12, Color.BLUE)
        val layer = """<layer name="Known" src="data/layer.png"/>"""
        val goodArchive = raw(image(layer), "data/layer.png" to good)
        expectRejected(goodArchive.copyOf(goodArchive.size - 22), "directory")
        val badPng = good.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        expectRejected(raw(image(layer), "data/layer.png" to badPng), "integrity")
        expectRejected(raw(image("""<filter src="data/other.xml"/>""")), "essential")
        expectRejected(raw(image("""<layer src="data/layer.png" composite-op="svg:dst-in"/>"""),
            "data/layer.png" to good), "blend mode")
        expectRejected(raw(image(layer)), "missing")
        expectRejected(raw("""<!DOCTYPE image>${image(layer)}""", "data/layer.png" to good), "declarations")
        expectRejected(raw(" ".repeat(ProOraLimits.MAX_XML_BYTES + 1)), "XML budget")
    }

    private fun expectRejected(bytes: ByteArray, reason: String) {
        val caught = runCatching { ProOraArchive.read(ByteArrayInputStream(bytes)) }.exceptionOrNull()
        assertTrue("Expected a recoverable OpenRaster failure, got $caught", caught is ProOraRejected)
        assertTrue("Expected $reason, got $caught", caught?.message?.contains(reason, ignoreCase = true) == true)
    }

    private fun image(children: String) = """<image version="0.0.6" w="64" h="64"><stack>$children</stack></image>"""

    private fun raw(xml: String, vararg assets: Pair<String, ByteArray>) =
        independentOraArchive(xml, assets.toList(), png(64, 64, Color.RED), png(32, 32, Color.RED))

    private fun png(width: Int, height: Int, color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            return ByteArrayOutputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally { bitmap.recycle() }
    }
}

/** Build an independent ZIP fixture without calling the product writer. */
internal fun independentOraArchive(
    xml: String, assets: List<Pair<String, ByteArray>>, merged: ByteArray, thumbnail: ByteArray
): ByteArray = ByteArrayOutputStream().use { bytes ->
    ZipOutputStream(bytes).use { zip ->
        val mime = "image/openraster".toByteArray()
        zip.putNextEntry(ZipEntry("mimetype").apply {
            method = ZipEntry.STORED
            size = mime.size.toLong()
            compressedSize = size
            crc = CRC32().apply { update(mime) }.value
        })
        zip.write(mime)
        zip.closeEntry()
        fun entry(name: String, payload: ByteArray) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(payload)
            zip.closeEntry()
        }
        entry("stack.xml", xml.toByteArray(Charsets.UTF_8))
        assets.forEach { (name, data) -> entry(name, data) }
        entry("mergedimage.png", merged)
        entry("Thumbnails/thumbnail.png", thumbnail)
    }
    bytes.toByteArray()
}
