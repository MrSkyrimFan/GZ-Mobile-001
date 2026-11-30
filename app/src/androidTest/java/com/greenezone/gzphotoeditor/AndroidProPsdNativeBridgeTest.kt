package com.greenezone.gzphotoeditor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.util.zip.InflaterInputStream

@RunWith(AndroidJUnit4::class)
class AndroidProPsdNativeBridgeTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val artboard = ProPixelSize(32, 32)
    private val lowerId = "30000000-0000-4000-8000-000000000001"
    private val upperId = "30000000-0000-4000-8000-000000000002"
    private val groupId = "30000000-0000-4000-8000-000000000003"

    @Test
    fun adoptedPsdLayersKeepStraightEncodedSourcesNativeOrderPlacementAndPixels() {
        val half = ProPixelSize(16, 16)
        val red = raster(half, false) { _, _ -> Color.RED }
        val blue = raster(half, true) { x, y -> if (x == 0 && y == 0) 0x00112443 else Color.BLUE }
        val output = raster(artboard, true) { x, y ->
            when {
                x < 16 && y < 16 -> Color.RED
                x >= 16 && y >= 16 && (x != 16 || y != 16) -> 0x807f7fff.toInt()
                else -> 0x00ffffff
            }
        }
        val input = ProPsdDocument(artboard, listOf(
            ProPsdLayer(150, "Lower", 0, 0, red, nativeId = lowerId),
            ProPsdLayer(305, "Upper", 16, 16, blue, opacity = 128, protection = 7, nativeId = upperId)
        ), output, selectedIds = listOf(305))
        val psdBytes = write(input)
        val source = ProPsdCodec.read(ByteArrayInputStream(psdBytes))
        val prepared = ProPsdNativeBridge.prepareImport(source, "Imported PSD")
        assertEquals(upperId, prepared.selectedLayerId)
        assertEquals(listOf("data/psd-layer-150.png", "data/psd-layer-305.png"), prepared.assets.map { it.path })
        val bluePng = prepared.assets.last().png.copyBytes()
        assertArrayEquals(byteArrayOf(0, 0x11, 0x24, 0x43, 0), firstScanline(bluePng).copyOf(5))
        val owned = ProOraSourceStore(context).stage(prepared.assets) {}
        try {
            val editable = prepared.materialize(context, owned.uris)
            assertEquals(listOf(lowerId, upperId), editable.layers.map { it.layerId })
            assertEquals(listOf(.25f, .75f), editable.layers.map { it.x })
            assertEquals(128 / 255f, editable.layers.last().opacity, 0f)
            assertFalse(requireNotNull(editable.layerTree).canEdit(upperId))
            assertArrayEquals(bluePng, requireNotNull(context.contentResolver.openInputStream(
                owned.uris.getValue("data/psd-layer-305.png"))).use { it.readBytes() })
            assertKnownPixels(editable)
            val decoded = requireNotNull(ProStore.decode(ProStore.encode(editable)))
            assertEquals(editable, decoded)
            assertKnownPixels(decoded)
            assertArrayEquals(psdBytes, write(input))
        } finally {
            owned.discardUnadopted()
        }
    }

    @Test
    fun nativeExportKeepsRasterContributionAndMattedMergedPreviewSeparate() {
        val blue = figure(upperId).copy(opacity = .5f)
        val original = ProDocument(listOf(blue), background = ProBackground.TRANSPARENT, canvasSize = artboard)
        val before = ProStore.encode(original)
        val prepared = ProPsdNativeBridge.prepareExport(context, original, "Native study", upperId)
        assertTrue(prepared.review.any { it.recordId == upperId && it.detail.contains("geometry") })
        assertTrue(prepared.review.any { it.recordId == upperId && it.detail.contains("eight-bit") })
        val archive = ProPsdCodec.read(ByteArrayInputStream(write(prepared.document)))
        val layer = archive.layers.single()
        assertEquals(upperId, layer.nativeId)
        assertEquals(layer.id, archive.selectedIds.single())
        assertEquals(20, layer.x)
        assertEquals(12, layer.y)
        assertEquals(128, layer.opacity)
        assertEquals(ProPixelSize(8, 8), layer.pixels.size)
        assertEquals(Color.BLUE, row(layer.pixels, 4)[4])
        assertEquals(0x807f7fff.toInt(), row(archive.composite, 16)[24])
        assertEquals(0x00ffffff, row(archive.composite, 0)[0])
        assertEquals(before, ProStore.encode(original))

        val tree = ProLayerTree(listOf(ProLayerNode.Group(groupId, "Group proof",
            listOf(ProLayerNode.Layer(upperId)), opacity = .5f)))
        val grouped = original.copy(layerTree = tree)
        val groupExport = ProPsdNativeBridge.prepareExport(context, grouped, "Group")
        val groupedArchive = ProPsdCodec.read(ByteArrayInputStream(write(groupExport.document)))
        val folder = groupedArchive.roots.single() as ProPsdFolder
        assertEquals(groupId, folder.nativeId)
        assertEquals(128, folder.opacity)
        assertEquals(128, groupedArchive.layers.single().opacity)
        assertEquals(Color.BLUE, row(groupedArchive.layers.single().pixels, 4)[4])
        assertEquals(0x40bfbfff, row(groupedArchive.composite, 16)[24])
        assertTrue(groupExport.review.any { it.recordId == groupId && it.detail.contains("group opacity") })
        assertEquals(.5f, (grouped.layerTree?.roots?.single() as ProLayerNode.Group).opacity, 0f)

        val locked = grouped.copy(layerTree = ProLayerTree(listOf(
            (tree.roots.single() as ProLayerNode.Group).copy(locked = true))))
        val groupFailure = runCatching { ProPsdNativeBridge.prepareExport(context, locked, "Group") }.exceptionOrNull()
        assertTrue(groupFailure is ProPsdRejected &&
            groupFailure.message.orEmpty().contains("Group proof") &&
            groupFailure.message.orEmpty().contains("no group lock"))
        val profiled = ProPsdDocument(archive.size, archive.layers, archive.composite,
            resources = listOf(ProPsdImageResource(1039, byteArrayOf(), byteArrayOf(1, 2, 3))))
        val profileFailure = runCatching { ProPsdNativeBridge.prepareImport(profiled, "Profiled") }.exceptionOrNull()
        assertTrue(profileFailure is ProPsdRejected && profileFailure.message.orEmpty().contains("color profile"))
    }

    private fun assertKnownPixels(document: ProDocument) {
        val bitmap: Bitmap = ProRaster.renderBoundSources(context, document, artboard.width, artboard.height, preview = false)
        try {
            assertEquals(Color.RED, bitmap.getPixel(4, 4))
            assertEquals(Color.TRANSPARENT, bitmap.getPixel(24, 4))
            val upper = bitmap.getPixel(24, 24)
            assertEquals(128, Color.alpha(upper))
            assertEquals(0, Color.red(upper))
            assertEquals(0, Color.green(upper))
            assertEquals(255, Color.blue(upper))
        } finally {
            bitmap.recycle()
        }
    }

    private fun firstScanline(png: ByteArray): ByteArray {
        val input = DataInputStream(ByteArrayInputStream(png))
        input.skipBytes(8)
        val chunks = ByteArrayOutputStream()
        while (input.available() > 0) {
            val size = input.readInt()
            val label = ByteArray(4).also(input::readFully).toString(Charsets.US_ASCII)
            val bytes = ByteArray(size).also(input::readFully)
            input.readInt()
            if (label == "IDAT") chunks.write(bytes)
        }
        return InflaterInputStream(ByteArrayInputStream(chunks.toByteArray())).use { it.readBytes() }
    }

    private fun raster(size: ProPixelSize, alpha: Boolean, value: (Int, Int) -> Int): ProPsdPixels =
        ProPsdPixels.fromArgbRows(size, alpha, {}) { y, row ->
            for (x in row.indices) row[x] = value(x, y)
        }

    private fun row(pixels: ProPsdPixels, y: Int): IntArray =
        IntArray(pixels.size.width).also { pixels.copyArgbRow(y, it) }

    private fun figure(id: String) = ProLayer(
        "", kind = ProLayerKind.SHAPE, name = "Blue patch", layerId = id, x = .75f, y = .5f,
        edits = EditDocument(creative = CreativeDocument(shapes = listOf(
            ShapeOverlay(width = .25f, height = .25f, color = Color.BLUE, filled = true)
        )))
    )

    private fun write(document: ProPsdDocument): ByteArray =
        ByteArrayOutputStream().also { ProPsdCodec.write(document, it) }.toByteArray()
}
