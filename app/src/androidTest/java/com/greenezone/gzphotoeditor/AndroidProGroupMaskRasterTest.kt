package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.ProBackground
import com.greenezone.gzphotoeditor.editor.ProCompoundMaskRaster
import com.greenezone.gzphotoeditor.editor.ProCompoundSelection
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerTree
import com.greenezone.gzphotoeditor.editor.ProMaskCoverage
import com.greenezone.gzphotoeditor.editor.ProMaskPoint
import com.greenezone.gzphotoeditor.editor.ProMaskStroke
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProRaster
import com.greenezone.gzphotoeditor.editor.ProSelectionCombine
import com.greenezone.gzphotoeditor.editor.ProSelectionOperation
import com.greenezone.gzphotoeditor.editor.ProSelectionShape
import com.greenezone.gzphotoeditor.editor.ProStore
import com.greenezone.gzphotoeditor.editor.withLayerTree
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidProGroupMaskRasterTest {
    @Test fun vectorAndPaintMaskMultiplyTheIsolatedOverlapOnceAndReopenWithTheSamePixels() {
        val selection = ProCompoundSelection(listOf(
            ProSelectionOperation(ProSelectionCombine.REPLACE,
                ProSelectionShape.Rectangle(.125, .125, .6875, .875)),
            ProSelectionOperation(ProSelectionCombine.SUBTRACT,
                ProSelectionShape.Rectangle(.375, .375, .625, .625))
        ))
        val mask = ProGroupMask(id(20), id(10), size, selection, ProMaskCoverage(listOf(
            dab(36, 36, 128), dab(18, 42, 0)
        )))
        val grouped = ProLayerNode.Group(id(10), "Partially transparent pair",
            listOf(ProLayerNode.Layer(id(2)), ProLayerNode.Layer(id(3))), opacity = .5f, mask = mask)
        val tree = ProLayerTree(listOf(ProLayerNode.Layer(id(1)), grouped))
        val document = composition(tree, 1, 2, 3)
        val source: (ProLayer, Int, Int) -> Int = { layer, x, _ ->
            when (layer.layerId) {
                id(1) -> if (x >= 52) Color.GREEN else Color.TRANSPARENT
                id(2) -> if (x < 48) Color.argb(128, 255, 0, 0) else Color.TRANSPARENT
                id(3) -> if (x in 12 until 48) Color.argb(128, 0, 0, 255) else Color.TRANSPARENT
                else -> error("Unexpected layer " + layer.layerId)
            }
        }

        val before = render(document, sample = source)
        try {
            assertRgba("Unmasked overlap at half group opacity", overlapResult(255), before.getPixel(18, 20))
            assertRgba("Painted 128 reveal inside the vector hole", overlapResult(128), before.getPixel(36, 36))
            assertRgba("Single red contributor", Color.argb(64, 255, 0, 0), before.getPixel(9, 18))
            assertEquals("Vector subtract clears existing child pixels", Color.TRANSPARENT, before.getPixel(28, 32))
            assertEquals("Paint conceals within the vector base", Color.TRANSPARENT, before.getPixel(18, 42))
            assertEquals("Outside the vector base", Color.TRANSPARENT, before.getPixel(5, 18))
            assertEquals("Unrelated sibling stays independent", Color.GREEN, before.getPixel(57, 32))

            val wire = ProStore.encode(document)
            assertEquals(13, JSONObject(wire).getInt("version"))
            val reopened = requireNotNull(ProStore.decode(wire))
            assertEquals(document, reopened)
            val reopenedGroup = requireNotNull(reopened.layerTree).node(grouped.id) as ProLayerNode.Group
            assertEquals(mask, reopenedGroup.mask)
            assertEquals(wire, ProStore.encode(reopened))
            val beforePixels = pixels(before)
            val after = render(reopened, sample = source)
            try {
                assertArrayEquals("Native reopen preserves every RGBA sample", beforePixels, pixels(after))
                val png = ByteArrayOutputStream().also { target ->
                    assertTrue(after.compress(Bitmap.CompressFormat.PNG, 100, target))
                }.toByteArray()
                val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
                try {
                    assertEquals(EDGE, decoded.width)
                    assertEquals(EDGE, decoded.height)
                    assertArrayEquals("Decoded PNG preserves every RGBA sample", beforePixels, pixels(decoded))
                } finally { decoded.recycle() }
            } finally { after.recycle() }
        } finally { before.recycle() }
    }

    @Test fun inspectionUsesDensityAndInversionWithoutSeamsOrLayerAlpha() {
        val space = ProPixelSize(517, 35)
        val painted = ProMaskStroke(listOf(ProMaskPoint(512f / 517f, 32f / 35f)), .15f, 128)
        val mask = ProGroupMask(id(24), id(14), space, coverage = ProMaskCoverage(listOf(painted)),
            density = 128, inverted = true)
        val solo = ProCompoundMaskRaster.groupMaskPreview(mask, space.width, space.height, overlay = false) {}
        val overlay = ProCompoundMaskRaster.groupMaskPreview(mask, space.width, space.height, overlay = true) {}
        val disabled = ProCompoundMaskRaster.groupMaskPreview(mask.copy(enabled = false),
            space.width, space.height, overlay = false) {}
        try {
            val centers = listOf(511 to 31, 512 to 31, 511 to 32, 512 to 32)
            for ((x, y) in centers) {
                // 128 painted becomes 127 on inversion, then 191 after applying density 128.
                assertEquals(Color.rgb(191, 191, 191), solo.getPixel(x, y))
                assertEquals(35, Color.alpha(overlay.getPixel(x, y)))
                assertEquals(Color.WHITE, disabled.getPixel(x, y))
            }
            // The unpainted area inverts to zero, then density 128 yields 127.
            assertEquals(Color.rgb(127, 127, 127), solo.getPixel(20, 5))
            assertEquals(70, Color.alpha(overlay.getPixel(20, 5)))
        } finally {
            solo.recycle()
            overlay.recycle()
            disabled.recycle()
        }
    }

    @Test fun clippedLayerCannotExpandMaskedGroupAlphaOrChangeAnUnrelatedSibling() {
        val vector = ProCompoundSelection(listOf(ProSelectionOperation(ProSelectionCombine.REPLACE,
            ProSelectionShape.Rectangle(0.0, 0.0, .5, 1.0))))
        val mask = ProGroupMask(id(21), id(11), size, vector, ProMaskCoverage(listOf(
            dab(36, 32, 128), dab(46, 32, 255)
        )))
        val tree = ProLayerTree(listOf(ProLayerNode.Layer(id(1)),
            ProLayerNode.Group(id(11), "Clip base", listOf(ProLayerNode.Layer(id(2))), opacity = .75f, mask = mask),
            ProLayerNode.Layer(id(3), clippingBase = id(11))))
        val document = composition(tree, 1, 2, 3)
        val source: (ProLayer, Int, Int) -> Int = { layer, x, _ ->
            when (layer.layerId) {
                id(1) -> if (x >= 52) Color.BLUE else Color.TRANSPARENT
                id(2) -> if (x < 40) Color.argb(128, 255, 0, 0) else Color.TRANSPARENT
                id(3) -> Color.GREEN
                else -> error("Unexpected layer " + layer.layerId)
            }
        }
        val final = render(document, sample = source)
        try {
            assertRgba("Clip changes color inside unchanged masked base alpha",
                Color.argb(96, 0, 255, 0), final.getPixel(10, 20))
            assertRgba("Clip stays inside the partial painted patch",
                Color.argb(48, 0, 255, 0), final.getPixel(36, 32))
            assertEquals("Clip cannot refill mask-zero group coverage", Color.TRANSPARENT, final.getPixel(34, 20))
            assertEquals("Paint cannot expose a group with no underlying pixels", Color.TRANSPARENT, final.getPixel(46, 32))
            assertEquals("Clip cannot claim a different sibling", Color.BLUE, final.getPixel(56, 32))
            val preview = render(document, preview = true, sample = source)
            try {
                assertArrayEquals("Equal-size preview and final rendering use the same group mask",
                    pixels(final), pixels(preview))
            } finally { preview.recycle() }
        } finally { final.recycle() }
    }

    private fun overlapResult(mask: Int): Int {
        val alpha = 128 / 255.0
        val redPremultiplied = alpha * (1.0 - alpha)
        val bluePremultiplied = alpha
        val overlapAlpha = redPremultiplied + bluePremultiplied
        val afterMaskAndOpacity = overlapAlpha * (mask / 255.0) * (128 / 255.0)
        return Color.argb((afterMaskAndOpacity * 255).roundToInt(),
            (255 * redPremultiplied / overlapAlpha).roundToInt(), 0,
            (255 * bluePremultiplied / overlapAlpha).roundToInt())
    }

    private fun assertRgba(label: String, expected: Int, actual: Int) {
        val named = listOf("alpha" to 24, "red" to 16, "green" to 8, "blue" to 0)
        for ((name, shift) in named) {
            val wanted = expected ushr shift and 255
            val found = actual ushr shift and 255
            val tolerance = if (shift == 24) 1 else 3
            assertTrue("$label $name expected $wanted, got $found", abs(wanted - found) <= tolerance)
        }
    }

    private fun pixels(bitmap: Bitmap): IntArray = IntArray(EDGE * EDGE).also {
        bitmap.getPixels(it, 0, EDGE, 0, 0, EDGE, EDGE)
    }

    private fun composition(tree: ProLayerTree, vararg ids: Int): ProDocument =
        ProDocument(layers = ids.map { index ->
            ProLayer("content://fixture/group-mask/$index", name = "Layer $index", sourceSize = size, layerId = id(index))
        }, background = ProBackground.TRANSPARENT, canvasSize = size).withLayerTree(tree)

    private fun render(
        document: ProDocument,
        preview: Boolean = false,
        sample: (ProLayer, Int, Int) -> Int
    ): Bitmap = ProRaster.renderWithLoader(document, EDGE, EDGE, preview) { layer, _, _ ->
        Bitmap.createBitmap(IntArray(EDGE * EDGE) { sample(layer, it % EDGE, it / EDGE) },
            EDGE, EDGE, Bitmap.Config.ARGB_8888)
    }

    private fun dab(x: Int, y: Int, value: Int) =
        ProMaskStroke(listOf(ProMaskPoint((x + .5f) / EDGE, (y + .5f) / EDGE)), 2f / EDGE, value)

    private fun id(index: Int) = "10000000-0000-0000-0000-" + index.toString(16).padStart(12, '0')

    private companion object {
        const val EDGE = 64
        val size = ProPixelSize(EDGE, EDGE)
    }
}
